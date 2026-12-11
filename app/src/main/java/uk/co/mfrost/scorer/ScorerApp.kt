package uk.co.mfrost.scorer

import android.app.Application
import android.content.Context
import uk.co.mfrost.scorer.core.library.ScoreStore
import java.io.File

class ScorerApp : Application() {

    /** One store per process, shared by the UI and the background sync worker. */
    val store: ScoreStore by lazy { ScoreStore(File(filesDir, "scores")) }

    companion object {
        fun store(context: Context): ScoreStore = (context.applicationContext as ScorerApp).store
    }
}
