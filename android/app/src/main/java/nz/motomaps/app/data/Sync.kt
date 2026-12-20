package nz.motomaps.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Sends completed rides to the account in the background, whenever signed in. */
object Sync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun push(context: Context) {
        val app = context.applicationContext
        scope.launch { runCatching { pushNow(app) }.onFailure { Log.w("MotoMaps", "completed ride sync failed", it) } }
    }

    /** Uploads rides not yet in the account, then fetches any from the account. */
    suspend fun pushNow(context: Context) {
        if (!Cloud.signedIn(context)) return
        val store = CompletedStore.get(context)
        val pending = store.rides.value.filter { !it.synced }
        if (pending.isNotEmpty()) store.markSynced(Cloud.uploadCompleted(context, pending))
        store.mergeFromCloud(Cloud.fetchCompleted(context))
    }
}
