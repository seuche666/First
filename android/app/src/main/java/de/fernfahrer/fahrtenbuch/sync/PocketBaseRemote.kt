package de.fernfahrer.fahrtenbuch.sync

/** Anmeldung an der NAS; [renew] verlängert sie oder meldet neu an (gespeichertes Passwort). */
interface AuthSession {
    val userId: String
    val token: String

    /** Neue Anmeldung; wirft [SyncException.LoginFailed], wenn das nicht geht. */
    suspend fun renew(): String
}

/** Die NAS für den [SyncEngine]: meldet bei abgelaufener Anmeldung einmal neu an und wiederholt. */
class PocketBaseRemote(
    private val client: PocketBaseClient,
    private val auth: AuthSession,
    private val device: String,
) : SyncRemote {
    override suspend fun pull(collection: String, after: SyncCursor?, limit: Int): List<SyncRecord> =
        withAuth { client.list(collection, after, limit, it) }

    override suspend fun push(records: List<SyncRecord>) =
        withAuth { client.upsert(records, auth.userId, device, it) }

    private suspend fun <T> withAuth(block: suspend (String) -> T): T = try {
        block(auth.token)
    } catch (e: PocketBaseClient.Unauthorized) {
        val token = auth.renew()
        try {
            block(token)
        } catch (again: PocketBaseClient.Unauthorized) {
            throw SyncException.LoginFailed("Anmeldung abgelaufen – bitte in den Einstellungen neu anmelden.")
        }
    }
}
