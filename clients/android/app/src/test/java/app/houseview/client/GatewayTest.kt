package app.houseview.client

import java.io.File
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test

class GatewayTest {
    @Test fun rejectsPublicOrMalformedPairing() {
        for(ticket in listOf("http://127.0.0.1:18473","https://example.invalid:18473","https://127.0.0.1:18473/other")) {
            assertTrue(runCatching{Gateway(ticket+"|"+"0".repeat(64)+"|"+"a".repeat(32))}.isFailure)
        }
    }
    @Test fun loopback() {
        val path=System.getenv("FICTIONAL_HOME")
        Assume.assumeTrue(path!=null)
        val (ticket,pin)=File(path!!).readLines()
        runBlocking {
            val parts=ticket.split('|')
            require(parts.first()=="https://127.0.0.1:18473")
            val bad=Gateway(parts[0]+"|"+"0".repeat(64)+"|"+parts[2])
            assertTrue(runCatching { bad.pair() }.isFailure)
            val gateway=Gateway(Gateway(ticket).pair())
            assertTrue(HomeSnapshot(gateway.json("weather")).tiles.isEmpty())
            val next=HomeSnapshot(gateway.json("unlock",JSONObject().put("pin",pin)))
            assertTrue(next.snow && next.particles.isNotEmpty() && next.tiles.size==1)
            assertFalse(next.canReceive)
            val first=CompletableDeferred<HomeSnapshot>()
            val socket=gateway.stream(object:WebSocketListener() {
                override fun onMessage(webSocket:WebSocket,text:String) { first.complete(HomeSnapshot(JSONObject(text))) }
                override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) { first.completeExceptionally(t) }
            })
            try {
                assertEquals(next.title,withTimeout(5000){first.await()}.title)
                assertTrue(socket.send("activity"))
                gateway.json("lock",JSONObject())
                assertTrue(runCatching { gateway.json("view") }.isFailure)
            } finally {socket.cancel()}
        }
    }
}
