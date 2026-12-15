package jp.ydog.kelpi.history

import android.content.Context
import java.nio.file.Path

/** Creates a reader under [Context.getFilesDir]. Each root is a relative, slash-separated child path. */
fun appPrivateHistoryReader(
    context: Context,
    host: String,
    roots: List<String>,
): HistoryReader = HistoryReader(host, TrustedHistoryBase(context.filesDir.toPath()), roots)

/** The caller owns this directory and trusts the directory and its ancestors to stay in place. */
internal class TrustedHistoryBase(
    directory: Path,
) {
    init {
        require(directory.isAbsolute)
    }

    val path: Path = directory.toRealPath()
}
