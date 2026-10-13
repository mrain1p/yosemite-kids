package io.yosemitekids.app.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Credentials that must not travel with the rest of the config: today just the
 * AI provider's API key.
 *
 * Everything else Yosemite Kids stores is family-local — losing it costs the parents
 * their curation. The API key is different: it is a real credential with a
 * balance attached, and it used to sit in the clear inside `config.json`, which
 * is listed in `backup_rules.xml` and so rides to Google's cloud backup. Here it
 * is Keystore-encrypted at rest, in [DeviceStores.SECRETS], and stays on the
 * device: that row and its plain twin [DeviceStores.SECRETS_PLAIN] are never
 * backed up and never travel, and guard 9 fails the gate if either row, or a
 * backup rule, says otherwise.
 *
 * Opening this costs a Keystore round trip, so callers only reach for it when
 * the family actually has AI screening set up — see [ConfigStore.load].
 */
class SecretStore(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        runCatching { DeviceStores.SECRETS.encryptedPrefs(appContext) }.getOrElse {
            // A wedged Keystore must not take AI screening down with it. This
            // file is kept out of backup the same way, so the key still never
            // leaves the device — it just isn't encrypted at rest.
            Diag.w("encrypted prefs unavailable — storing plainly", it)
            DeviceStores.SECRETS_PLAIN.prefs(appContext)
        }
    }

    fun aiApiKey(): String = runCatching { prefs.getString(KEY_AI, "").orEmpty() }.getOrDefault("")

    fun setAiApiKey(value: String) {
        runCatching { prefs.edit().putString(KEY_AI, value).apply() }
    }

    private companion object {
        const val KEY_AI = "ai_api_key"
    }
}
