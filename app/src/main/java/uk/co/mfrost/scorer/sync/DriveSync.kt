package uk.co.mfrost.scorer.sync

import android.accounts.Account
import android.accounts.AccountManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import uk.co.mfrost.scorer.core.library.ScoreStore
import uk.co.mfrost.scorer.core.sync.SyncAction
import uk.co.mfrost.scorer.core.sync.SyncPlanner
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Two-way sync between the local [ScoreStore] and a folder in the user's
 * Google Drive ("Scorer" by default, configurable via [syncFolderPath]).
 *
 * Each score is a single `<title>.musicxml` file, tagged with the score id
 * and modification time in Drive `appProperties`, so the files are ordinary
 * MusicXML that desktop notation programs can open straight from Drive.
 * What to do is decided by [SyncPlanner] (last-write-wins, with a baseline
 * so deletions propagate); this class only talks to Drive.
 *
 * Access uses the `drive.file` scope (only files this app created), granted
 * via the AuthorizationClient API: the system account picker chooses the
 * Google account, then [authorize] asks for consent if needed. Files placed in
 * the folder by other apps aren't visible; import those via the file picker.
 */
class DriveSync(private val context: Context, private val store: ScoreStore) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()
    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val log = SyncLog(context)

    fun logText(): String = log.read()

    fun clearLog() = log.clear()

    fun accountPickerIntent(): Intent =
        AccountManager.newChooseAccountIntent(null, null, arrayOf(GOOGLE_ACCOUNT_TYPE), null, null, null, null)

    fun accountFromPickerResult(data: Intent?): Account? {
        val name = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: return null
        return Account(name, GOOGLE_ACCOUNT_TYPE)
    }

    fun currentAccount(): Account? =
        prefs.getString(KEY_ACCOUNT_NAME, null)?.let { Account(it, GOOGLE_ACCOUNT_TYPE) }

    fun isSignedIn(): Boolean = currentAccount() != null

    /**
     * Requests drive.file access for [account]. Returns a [PendingIntent] to
     * launch for consent, or null if access is already granted (in which case
     * the account is remembered immediately).
     */
    suspend fun authorize(account: Account): PendingIntent? {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .setAccount(account)
            .build()
        val result = Identity.getAuthorizationClient(context).authorize(request).await()
        return if (result.hasResolution()) {
            result.pendingIntent
        } else {
            markSignedIn(account)
            null
        }
    }

    fun finishAuthorization(account: Account, data: Intent?): Boolean = runCatching {
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        markSignedIn(account)
        true
    }.getOrDefault(false)

    private fun markSignedIn(account: Account) {
        prefs.edit { putString(KEY_ACCOUNT_NAME, account.name) }
    }

    /** Forgets the account locally and resets the baseline; doesn't revoke the grant on Google's side. */
    fun signOut() {
        prefs.edit { remove(KEY_ACCOUNT_NAME) }
        stateFile.delete()
    }

    fun syncFolderPath(): String = prefs.getString(KEY_SYNC_FOLDER, ROOT_NAME) ?: ROOT_NAME

    /** Changing the folder resets the baseline, so nothing is mistaken for a deletion. */
    fun setSyncFolderPath(path: String) {
        val cleaned = path.trim().trim('/').ifEmpty { ROOT_NAME }
        prefs.edit { putString(KEY_SYNC_FOLDER, cleaned) }
        stateFile.delete()
    }

    suspend fun sync(): SyncResult = withContext(Dispatchers.IO) {
        val account = currentAccount() ?: return@withContext SyncResult(error = "Not signed in")
        log.add("Sync started")
        val result = withTimeoutOrNull(SYNC_TIMEOUT_MS) { runSync(account) }
            ?: SyncResult(error = "Sync timed out after ${SYNC_TIMEOUT_MS / 1000}s").also { log.add(it.error!!) }
        if (result.error == null) log.add("Sync finished: ↑${result.uploaded} ↓${result.downloaded} ✕${result.deleted}")
        result
    }

    private data class RemoteFile(val fileId: String, val scoreId: String, val updatedAt: Long, val name: String)

    private suspend fun runSync(account: Account): SyncResult = try {
        val token = withTimeoutOrNull(AUTH_TIMEOUT_MS) { getAuthToken(account) }
            ?: throw IOException("Drive authentication timed out")
        val rootId = ensureRootFolder(token)
        val remote = listRemote(rootId, token).associateBy { it.scoreId }
        val locals = store.list().associateBy { it.id }
        log.add("Found ${remote.size} remote, ${locals.size} local score(s)")

        val localTimes = locals.mapValues { it.value.updatedAt }
        val remoteTimes = remote.mapValues { it.value.updatedAt }
        val actions = SyncPlanner.plan(localTimes, remoteTimes, readBaseline())
        var up = 0
        var down = 0
        var deleted = 0
        val changed = HashSet<String>()
        for (action in actions) {
            currentCoroutineContext().ensureActive()
            val id = action.id
            when (action) {
                is SyncAction.Upload -> {
                    val entry = locals.getValue(id)
                    log.add("Uploading '${entry.title}'")
                    upload(rootId, remote[id]?.fileId, id, entry.title, entry.updatedAt, store.readBytes(id), token)
                    up++
                }
                is SyncAction.Download -> {
                    val r = remote.getValue(id)
                    log.add("Downloading $id")
                    store.writeSynced(id, download(r.fileId, token), r.updatedAt, r.name)
                    changed += id
                    down++
                }
                is SyncAction.DeleteLocal -> {
                    log.add("Deleting local copy of '${locals[id]?.title}'")
                    store.delete(id)
                    changed += id
                    deleted++
                }
                is SyncAction.DeleteRemote -> {
                    log.add("Deleting remote copy of $id")
                    delete("$DRIVE_API/files/${remote.getValue(id).fileId}", token)
                    deleted++
                }
            }
        }
        writeBaseline(SyncPlanner.nextBaseline(localTimes, remoteTimes, actions))
        SyncResult(up, down, deleted, changed)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val message = e.message ?: e.javaClass.simpleName
        log.add("Sync failed: ${e.javaClass.simpleName}: $message")
        SyncResult(error = message)
    }

    // ---- Drive calls ------------------------------------------------------

    private suspend fun getAuthToken(account: Account): String = suspendCancellableCoroutine { cont ->
        val thread = Thread({
            try {
                val token = GoogleAuthUtil.getToken(context, account, "oauth2:$DRIVE_FILE_SCOPE")
                if (cont.isActive) cont.resume(token)
            } catch (e: Exception) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }, "scorer-drive-auth").apply { isDaemon = true }
        thread.start()
        cont.invokeOnCancellation { thread.interrupt() }
    }

    private suspend fun ensureRootFolder(token: String): String {
        val segments = syncFolderPath().split("/").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(ROOT_NAME) }
        var parentId: String? = null
        for (segment in segments) parentId = ensureFolder(segment, parentId, token)
        return parentId!!
    }

    private suspend fun ensureFolder(name: String, parentId: String?, token: String): String {
        val parentClause = if (parentId != null) " and '$parentId' in parents" else ""
        val q = "mimeType='$FOLDER_MIME' and name='${escapeQuery(name)}' and trashed=false$parentClause"
        val body = String(get("$DRIVE_API/files?q=${enc(q)}&fields=files(id)&spaces=drive", token))
        JSONObject(body).optJSONArray("files")?.let { if (it.length() > 0) return it.getJSONObject(0).getString("id") }
        val meta = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
        if (parentId != null) meta.put("parents", JSONArray().put(parentId))
        val created = send(Request.Builder().url("$DRIVE_API/files?fields=id").post(meta.toString().toRequestBody(JSON_MEDIA)), token)
        return JSONObject(String(created)).getString("id")
    }

    private suspend fun listRemote(rootId: String, token: String): List<RemoteFile> {
        val q = "'$rootId' in parents and mimeType!='$FOLDER_MIME' and trashed=false"
        val out = mutableListOf<RemoteFile>()
        var pageToken: String? = null
        do {
            val page = pageToken?.let { "&pageToken=${enc(it)}" } ?: ""
            val body = String(get("$DRIVE_API/files?q=${enc(q)}&pageSize=1000&fields=nextPageToken,files(id,name,appProperties)&spaces=drive$page", token))
            val json = JSONObject(body)
            val files = json.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val props = f.optJSONObject("appProperties") ?: continue
                val scoreId = props.optString(PROP_SCORE_ID)
                if (scoreId.isEmpty()) continue
                out += RemoteFile(
                    f.getString("id"),
                    scoreId,
                    props.optString(PROP_UPDATED_AT).toLongOrNull() ?: 0L,
                    f.optString("name").removeSuffix(".musicxml"),
                )
            }
            pageToken = json.optString("nextPageToken").ifEmpty { null }
        } while (pageToken != null)
        return out
    }

    /** Creates or replaces a score file, metadata and content in one multipart request. */
    private suspend fun upload(rootId: String, fileId: String?, scoreId: String, title: String, updatedAt: Long, bytes: ByteArray, token: String) {
        val meta = JSONObject()
            .put("name", "${safeFileName(title)}.musicxml")
            .put("appProperties", JSONObject().put(PROP_SCORE_ID, scoreId).put(PROP_UPDATED_AT, updatedAt.toString()))
        if (fileId == null) meta.put("parents", JSONArray().put(rootId)).put("mimeType", MUSICXML_MIME)
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(JSON_MEDIA))
            .addPart(bytes.toRequestBody(MUSICXML_MIME.toMediaType()))
            .build()
        val request = if (fileId == null) {
            Request.Builder().url("$UPLOAD_API/files?uploadType=multipart&fields=id").post(body)
        } else {
            Request.Builder().url("$UPLOAD_API/files/$fileId?uploadType=multipart&fields=id").patch(body)
        }
        send(request, token)
    }

    private suspend fun download(fileId: String, token: String): ByteArray = get("$DRIVE_API/files/$fileId?alt=media", token)

    private suspend fun get(url: String, token: String): ByteArray = send(Request.Builder().url(url).get(), token)

    private suspend fun delete(url: String, token: String) {
        send(Request.Builder().url(url).delete(), token, allowNotFound = true)
    }

    private suspend fun send(builder: Request.Builder, token: String, allowNotFound: Boolean = false): ByteArray =
        suspendCancellableCoroutine { cont ->
            val call = http.newCall(builder.header("Authorization", "Bearer $token").build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            val bytes = it.body.bytes()
                            if (!it.isSuccessful && !(allowNotFound && it.code == 404)) {
                                throw IOException("Drive request failed: ${it.code}")
                            }
                            bytes
                        }
                    }
                    result.fold(
                        onSuccess = { if (cont.isActive) cont.resume(it) },
                        onFailure = { if (cont.isActive) cont.resumeWithException(it) },
                    )
                }
            })
        }

    // ---- Baseline -----------------------------------------------------------

    private val stateFile: File by lazy { File(context.filesDir, "sync-state.json") }

    private fun readBaseline(): Map<String, Long> = runCatching {
        val obj = JSONObject(stateFile.readText())
        buildMap { for (key in obj.keys()) put(key, obj.optLong(key)) }
    }.getOrDefault(emptyMap())

    private fun writeBaseline(state: Map<String, Long>) {
        val obj = JSONObject()
        for ((id, t) in state) obj.put(id, t)
        runCatching { stateFile.writeText(obj.toString()) }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun escapeQuery(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

    private fun safeFileName(title: String) =
        title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "Untitled" }.take(100)

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
    }

    companion object {
        private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val DRIVE_API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3"
        private const val ROOT_NAME = "Scorer"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val MUSICXML_MIME = "application/vnd.recordare.musicxml+xml"
        private const val GOOGLE_ACCOUNT_TYPE = "com.google"
        private const val PREFS_NAME = "drive_sync"
        private const val KEY_ACCOUNT_NAME = "account_name"
        private const val KEY_SYNC_FOLDER = "sync_folder_path"
        private const val PROP_SCORE_ID = "scoreId"
        private const val PROP_UPDATED_AT = "updatedAt"
        private val JSON_MEDIA = "application/json; charset=UTF-8".toMediaType()
        private const val AUTH_TIMEOUT_MS = 30_000L
        private const val SYNC_TIMEOUT_MS = 2 * 60 * 1000L
    }
}
