package nz.motomaps.app.data

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import nz.motomaps.app.BuildConfig

/**
 * The MotoMaps account: the same Firebase project as the website, so the
 * rides you plan on the computer appear here after signing in with the
 * same Google account.
 */
object Cloud {
    private var app: FirebaseApp? = null

    fun init(context: Context): FirebaseApp {
        app?.let { return it }
        val existing = FirebaseApp.getApps(context).firstOrNull()
        val a = existing ?: FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder()
                .setApiKey(BuildConfig.FIREBASE_API_KEY)
                .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                .build(),
        )
        app = a
        return a
    }

    private fun auth(context: Context) = FirebaseAuth.getInstance(init(context))

    fun userEmail(context: Context): String? = auth(context).currentUser?.let { it.email ?: it.displayName ?: "Signed in" }

    /** Shows the Google account picker, then signs in to MotoMaps. Needs an Activity context. */
    suspend fun signIn(activity: Context) {
        val manager = CredentialManager.create(activity)
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(BuildConfig.GOOGLE_WEB_CLIENT_ID)
            .setFilterByAuthorizedAccounts(false)
            .setAutoSelectEnabled(false)
            .build()
        val result = try {
            manager.getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
        } catch (e: NoCredentialException) {
            // No Google account on the phone yet: the "Sign in with Google" screen lets you add one.
            val button = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()
            manager.getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(button).build())
        }
        val cred = result.credential
        if (cred !is CustomCredential || cred.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw IllegalStateException("Google didn't return an account")
        }
        val google = GoogleIdTokenCredential.createFrom(cred.data)
        auth(activity).signInWithCredential(GoogleAuthProvider.getCredential(google.idToken, null)).await()
    }

    fun signOut(context: Context) = auth(context).signOut()

    /** Downloads every planned ride from users/{uid}/rides. */
    suspend fun fetchRides(context: Context): List<Ride> {
        val user = auth(context).currentUser ?: throw IllegalStateException("Not signed in")
        val snap = FirebaseFirestore.getInstance(init(context))
            .collection("users").document(user.uid).collection("rides").get().await()
        return snap.documents.mapNotNull { d ->
            val text = d.getString("json") ?: return@mapNotNull null
            Ride.fromWebJson(text)?.let { r -> r.copy(id = r.id.ifEmpty { d.id }, from = "cloud") }
        }.filter { it.wps.size >= 2 }
    }

    private fun ridden(context: Context) = auth(context).currentUser?.let { u ->
        FirebaseFirestore.getInstance(init(context)).collection("users").document(u.uid).collection("ridden")
    }

    fun signedIn(context: Context) = auth(context).currentUser != null

    /**
     * Saves completed rides to users/{uid}/ridden/{id}, with the ride as JSON in
     * the field "json", the same way the website keeps planned rides.
     * Returns the ids that were saved.
     */
    suspend fun uploadCompleted(context: Context, rides: List<CompletedRide>): List<String> {
        val col = ridden(context) ?: return emptyList()
        val done = ArrayList<String>()
        for (r in rides) {
            val text = Ride.json.encodeToString(CompletedRide.serializer(), r).let { t ->
                // "synced" is only for the phone
                Ride.json.parseToJsonElement(t).let { e ->
                    kotlinx.serialization.json.JsonObject(e.jsonObjectOrEmpty().filterKeys { it != "synced" }).toString()
                }
            }
            col.document(r.id).set(mapOf("json" to text, "saved" to System.currentTimeMillis())).await()
            done += r.id
        }
        return done
    }

    suspend fun fetchCompleted(context: Context): List<CompletedRide> {
        val col = ridden(context) ?: return emptyList()
        return col.get().await().documents.mapNotNull { d ->
            d.getString("json")?.let { runCatching { Ride.json.decodeFromString(CompletedRide.serializer(), it) }.getOrNull() }
        }
    }

    private fun kotlinx.serialization.json.JsonElement.jsonObjectOrEmpty() =
        (this as? kotlinx.serialization.json.JsonObject) ?: kotlinx.serialization.json.JsonObject(emptyMap())
}
