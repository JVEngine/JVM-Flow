import io.jflow.JFlow
import io.jflow.intent.LockFile
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

fun main(args: Array<String>) {
    val file = Path.of(args.firstOrNull() ?: "examples/kotlin/mask.jflow")
    val jflow = JFlow.offline(true)
    val program = jflow.compile(
        Files.readString(file), file.toString(), LockFile.load(LockFile.pathFor(file)), false, false
    ).program()

    fun mask(text: String) = jflow.callIntent(
        program, "mask_digits", listOf(text), System.out, InputStream.nullInputStream()
    )

    val masked = mask("Ref 4821")
    check(masked == "Ref ****")
    check(mask("No digits") == "No digits")
    println(masked)
}
