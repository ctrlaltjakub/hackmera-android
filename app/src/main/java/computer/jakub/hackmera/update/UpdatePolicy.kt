package computer.jakub.hackmera.update

import org.json.JSONObject

/** Attempts are per installed version. A clock correction must never disable checks. */
internal fun dueForCheck(installed:String, lastVersion:String?, lastAttempt:Long, now:Long):Boolean =
    installed!=lastVersion || lastAttempt<=0 || now<lastAttempt || now-lastAttempt>=86_400_000L

internal fun AppRelease.saved():String=JSONObject().apply {
    put("version",version)
    put("url",url)
    put("sha256",sha256)
    put("size",size)
    put("notes",notes)
}.toString()

internal fun cachedOffer(value:String?,installed:String):AppRelease?=runCatching {
    val json=JSONObject(value ?: return null)
    val version=json.getString("version")
    if(!ReleaseFeed.isNewer(version,installed)) return null
    AppRelease(version,json.getString("url"),json.getString("sha256"),json.getLong("size"),json.getString("notes"))
}.getOrNull()

internal data class ApkIdentity(
    val packageName:String,
    val version:String?,
    val code:Long,
    val signers:Set<String>,
    val minimumSdk:Int
)

/** GitHub identifies a release. Only the installed app's signing key can authorize it. */
internal fun acceptsUpdate(current:ApkIdentity, candidate:ApkIdentity, expected:String, sdk:Int):Boolean =
    candidate.packageName==current.packageName && candidate.version==expected &&
        current.version!=null && ReleaseFeed.isNewer(expected,current.version) &&
        candidate.code>current.code && candidate.minimumSdk<=sdk &&
        current.signers.isNotEmpty() && candidate.signers==current.signers
