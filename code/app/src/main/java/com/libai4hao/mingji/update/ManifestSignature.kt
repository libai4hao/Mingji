// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import android.content.Context
import org.json.JSONObject
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** One public key trusted to sign update manifests, named by the key id its signatures carry. */
data class ManifestKey(val id: String, val publicKey: PublicKey)

/**
 * The detached signature of release.json. A manifest decides which package is downloaded, from where
 * and against which digest it is checked, so a manifest is only acted on when it carries a valid
 * signature from a key built into the app, wherever it was read from. The signature file is text:
 *
 *     mingji-manifest-v1
 *     <key id>
 *     <base64 of the DER ECDSA P-256 signature (SHA-256) over the exact manifest bytes>
 *
 * The key id lets one build trust both the current key and its successor during a rotation: the
 * signer names its key, and this app accepts it only if that id is one of the keys it ships with.
 */
object ManifestSignature {
    const val HEADER = "mingji-manifest-v1"
    const val KEYS_ASSET = "update/manifest_keys.json"
    private const val ALGORITHM = "SHA256withECDSA"

    /** A trusted key, or null when the entry is malformed: one unusable key is left out, not fatal. */
    fun parseKey(id: String, encoded: String): ManifestKey? = runCatching {
        val cleanId = id.trim()
        require(cleanId.isNotEmpty())
        val bytes = Base64.getDecoder().decode(encoded.trim())
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
        ManifestKey(cleanId, key)
    }.getOrNull()

    /** The keys this build trusts to sign a manifest. Read from the asset; empty when it is unusable. */
    fun builtIn(context: Context): List<ManifestKey> =
        runCatching { context.assets.open(KEYS_ASSET).bufferedReader().use { it.readText() } }
            .mapCatching { parseKeys(it) }
            .getOrElse { emptyList() }

    fun parseKeys(json: String): List<ManifestKey> {
        val root = JSONObject(json)
        val array = root.optJSONArray("keys") ?: throw IllegalArgumentException("keys missing")
        val keys = (0 until array.length()).mapNotNull { index ->
            val entry = runCatching { array.getJSONObject(index) }.getOrNull() ?: return@mapNotNull null
            parseKey(entry.optString("id"), entry.optString("public_key"))
        }
        require(keys.isNotEmpty()) { "no usable manifest key" }
        require(keys.map { it.id }.toSet().size == keys.size) { "duplicate manifest key id" }
        return keys
    }

    /** The key id and raw signature of a signature file, or null when it is not in the expected form. */
    fun parse(text: String): Pair<String, ByteArray>? {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size != 3 || lines[0] != HEADER) return null
        val keyId = lines[1]
        if (keyId.isEmpty()) return null
        val signature = runCatching { Base64.getDecoder().decode(lines[2]) }.getOrNull() ?: return null
        if (signature.isEmpty()) return null
        return keyId to signature
    }

    /** True only when [signature] is a valid signature over these exact [manifestBytes] by a trusted key. */
    fun verify(manifestBytes: ByteArray, signature: String, keys: List<ManifestKey>): Boolean {
        val (keyId, sig) = parse(signature) ?: return false
        val key = keys.firstOrNull { it.id == keyId } ?: return false
        return runCatching {
            Signature.getInstance(ALGORITHM).run {
                initVerify(key.publicKey)
                update(manifestBytes)
                verify(sig)
            }
        }.getOrDefault(false)
    }

    /** Signs [manifestBytes] with the offline key; used by release tooling and tests, not by the app. */
    fun sign(manifestBytes: ByteArray, privateKey: PrivateKey, keyId: String): String {
        require(keyId.isNotBlank() && !keyId.contains('\n'))
        val sig = Signature.getInstance(ALGORITHM).run {
            initSign(privateKey)
            update(manifestBytes)
            sign()
        }
        return "$HEADER\n$keyId\n${Base64.getEncoder().encodeToString(sig)}\n"
    }
}