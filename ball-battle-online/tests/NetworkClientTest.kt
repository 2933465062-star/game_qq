import com.ballbattle.game.NetworkClient
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

fun main() {
    val opened = AtomicBoolean(false)
    val states = AtomicInteger(0)
    lateinit var client: NetworkClient
    client = NetworkClient(
        "ws://localhost:8787",
        onOpen = {
            opened.set(true)
            client.send("{\"type\":\"join\",\"name\":\"Kotlin测试\"}")
        },
        onMessage = { raw ->
            if (raw.contains("\"type\":\"state\"")) states.incrementAndGet()
        },
        onStatus = { println("status: $it") }
    )
    client.connect()
    Thread.sleep(2000)
    val ok = opened.get() && states.get() > 5 && client.connected
    client.close()
    println("KOTLIN WS OK | opened=${opened.get()} states=${states.get()} ok=$ok")
    if (!ok) System.exit(1)
}
