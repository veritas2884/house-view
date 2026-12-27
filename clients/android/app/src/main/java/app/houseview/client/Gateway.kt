package app.houseview.client

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

data class Track(val x:Float,val y:Float,val dx:Float,val dy:Float,val period:Float,val phase:Float,val size:Float)
data class HouseTile(val id:String,val label:String,val value:String,val detail:String)
data class Marker(val zone:String,val x:Float,val y:Float)

private fun JSONArray?.strings() = if (this == null) emptyList() else List(length()) { getString(it) }
private fun <T> JSONArray?.rows(read:(JSONObject)->T):List<T> =
    if(this == null) emptyList() else List(length()) {read(getJSONObject(it))}
private fun JSONObject.number(name:String) = getDouble(name).toFloat()

class HomeSnapshot(val raw:JSONObject) {
    val title = raw.getString("title")
    val temperature = raw.getString("temperature")
    val condition = raw.getString("condition")
    val actions = raw.optJSONArray("actions").strings()
    val floors = raw.optJSONArray("floors").strings()
    val insights = raw.optJSONArray("insights").strings()
    val incoming = raw.optJSONArray("incoming").strings()
    val wall = raw.optBoolean("wall")
    val art = raw.optBoolean("art")
    val day = raw.optBoolean("day")
    val canReceive = raw.optBoolean("canReceive")
    val controlURL = raw.optString("controlURL")
    val snow = raw.optBoolean("snow")
    val tiles = raw.optJSONArray("tiles").rows {
        HouseTile(it.getString("id"),it.getString("label"),it.getString("value"),it.getString("detail"))
    }
    val cameras = raw.optJSONArray("cameras").rows {
        CameraSlot(it.getString("slot"),it.getString("label"))
    }.filter { wall && it.slot in setOf("driveway","door","garage") }
    val pins = raw.optJSONArray("pins").rows {Marker(it.getString("zone"),it.number("x"),it.number("y"))}
    val particles = raw.optJSONArray("particles").rows {
        Track(it.number("x"),it.number("y"),it.number("dx"),it.number("dy"),it.number("period"),it.number("phase"),it.number("size"))
    }
    fun details(id:String) = raw.getJSONObject("details").optJSONArray(id).strings()
}

class Vault(context:Context) {
    private val prefs = context.getSharedPreferences("houseview",Context.MODE_PRIVATE)
    private val alias = "house-screen"
    private fun key():SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        (store.getKey(alias,null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance("AES","AndroidKeyStore").apply {init(spec)}.generateKey()
    }
    fun save(value:String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        require(cipher.iv.size==12)
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray())
        check(prefs.edit().putString("screen",Base64.encodeToString(sealed,Base64.NO_WRAP)).commit())
    }
    fun load():Gateway? = runCatching {
        val sealed = Base64.decode(prefs.getString("screen",null) ?: return null,Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,sealed,0,12))
        Gateway(String(cipher.doFinal(sealed,12,sealed.size-12)))
    }.getOrNull()
    fun forget() {
        check(prefs.edit().clear().commit())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null);deleteEntry(alias) }
    }
}

private class PrivateCA(private val pin:String):X509TrustManager {
    override fun checkClientTrusted(chain:Array<X509Certificate>,authType:String) { throw CertificateException() }
    override fun getAcceptedIssuers():Array<X509Certificate> = emptyArray()
    override fun checkServerTrusted(chain:Array<X509Certificate>,authType:String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException()
        leaf.checkValidity()
        val hash = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
        if (hash.joinToString("") { "%02x".format(it) } != pin) throw CertificateException()
    }
}

class Gateway(encoded:String) {
    private val parts = encoded.trim().split('|')
    init {
        require(parts.size==3 && parts[0].matches(Regex("""https://(?:10\.[0-9]{1,3}|192\.168|172\.(?:1[6-9]|2[0-9]|3[01])|127\.0)\.[0-9]{1,3}\.[0-9]{1,3}:18473""")))
        require(parts[1].matches(Regex("[a-f0-9]{64}")) && parts[2].matches(Regex("[a-zA-Z0-9_-]{32}|[a-zA-Z0-9_-]{48}")))
    }
    private val trust = PrivateCA(parts[1])
    private val tls = SSLContext.getInstance("TLS").apply { init(null,arrayOf(trust),null) }
    private val client = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory,trust)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).proxy(java.net.Proxy.NO_PROXY)
        .callTimeout(45,TimeUnit.SECONDS).readTimeout(40,TimeUnit.SECONDS).pingInterval(22,TimeUnit.SECONDS).build()
    private fun request(path:String):Request.Builder {
        val req = Request.Builder().url(parts[0]+"/v1/"+path)
        if(path!="pair") req.header("Authorization","Bearer "+parts[2])
        return req
    }
    fun stream(listener:WebSocketListener) = client.newWebSocket(request("live").build(),listener)
    // Closing the dialog cancels the socket even if a blocking read is waiting on HA.
    suspend fun frames(slot:String, accept:(android.graphics.Bitmap)->Unit) = coroutineScope {
        val request = client.newCall(request("camera/$slot/live").build())
        request.timeout().timeout(65,TimeUnit.SECONDS)
        val job=async(Dispatchers.IO) {
            request.execute().use { response ->
                check(response.code==200)
                val input=checkNotNull(response.body).source()
                while(isActive && !input.exhausted()) {
                    val n=input.readInt()
                    require(n in 4..9000000)
                    val frame=decodeFrame(input.readByteArray(n.toLong()),1600)
                    withContext(Dispatchers.Main) { accept(frame) }
                }
            }
        }
        try { job.await() } finally { request.cancel() }
    }
    suspend fun pair():String {
        require(parts[2].length == 32)
        val token = json("pair",JSONObject().put("code",parts[2])).getString("token")
        require(token.length == 48)
        return parts.take(2).joinToString("|")+"|"+token
    }
    suspend fun data(path:String,body:JSONObject?=null,pcm:ByteArray?=null):ByteArray = withContext(Dispatchers.IO) {
        val req = request(path)
        if(pcm!=null) req.post(pcm.toRequestBody("application/octet-stream".toMediaType()))
        else if(body!=null) req.post(body.toString().toRequestBody("application/json".toMediaType()))
        client.newCall(req.build()).execute().use { response ->
            check(response.code == 200)
            checkNotNull(response.body).bytes()
        }
    }
    suspend fun json(path:String,body:JSONObject?=null,pcm:ByteArray?=null) = JSONObject(String(data(path,body,pcm)))
}
