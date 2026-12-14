package com.kids.panplayer.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import java.io.File

/**
 * 本地视频 / U 盘读取。
 *
 * 走 SAF（Storage Access Framework）：用户选一次目录，系统授予长期读取权限，
 * 之后按 documentId 逐级列目录。U 盘、移动硬盘、SD 卡都通过同一个入口选择，
 * 不需要 READ_EXTERNAL_STORAGE，也不用为 Android 5 和 10+ 分别写两套。
 */
object LocalFiles {

    private const val TAG = "LocalFiles"

    /** 老电视盒子没有系统目录选择器时的兜底：直接把绝对路径存成 "path:/xxx" */
    private const val PATH_PREFIX = "path:"

    private val PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    /** 已授权的根目录 */
    fun rootUri(context: Context): Uri? {
        val s = Prefs.get(context).localTreeUri
        if (s.isBlank() || s.startsWith(PATH_PREFIX)) return null
        return runCatching { Uri.parse(s) }.getOrNull()
    }

    /** 是不是"直接读路径"的兜底模式 */
    fun isPathMode(context: Context): Boolean =
        Prefs.get(context).localTreeUri.startsWith(PATH_PREFIX)

    fun pathRoot(context: Context): String =
        Prefs.get(context).localTreeUri.removePrefix(PATH_PREFIX)

    /** 兜底模式：直接用一个目录路径当根（一般用来读 U 盘） */
    fun savePathRoot(context: Context, path: String) {
        val p = Prefs.get(context)
        p.localTreeUri = PATH_PREFIX + path
        p.localTreeName = path.substringAfterLast('/').ifBlank { path }
        p.localRootDoc = path
        p.localIsTree = false
    }

    fun hasRoot(context: Context): Boolean =
        isPathMode(context) || rootUri(context) != null

    fun rootName(context: Context): String = Prefs.get(context).localTreeName

    /** 根目录对应的 documentId，就是浏览起点 */
    fun rootDocId(context: Context): String? {
        if (isPathMode(context)) return pathRoot(context)
        // 首选选择目录时算好的那个；没有才回头从 uri 里反推
        val saved = Prefs.get(context).localRootDoc
        if (saved.isNotBlank()) return saved
        val uri = rootUri(context) ?: return null
        return guessDocId(uri)
    }

    private fun tryTreeDocId(uri: Uri): String? =
        runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()

    /**
     * 从各种形状的 uri 里猜出 documentId。
     *
     * 目前见过的几种：
     *  content://…/tree/primary%3AMovies        → primary:Movies
     *  content://…/tree/primary%3AMovies/document/primary%3AMovies%2Fa.mp4 → 同上（tree 段优先）
     *  content://…/document/primary%3AMovies     → primary:Movies
     *  content://…/root/primary                  → primary:
     */
    private fun guessDocId(uri: Uri): String? {
        tryTreeDocId(uri)?.let { return it }
        val segs = uri.pathSegments ?: return uri.lastPathSegment
        val docIdx = segs.indexOfFirst { it == "document" || it == "tree" }
        if (docIdx >= 0 && docIdx + 1 < segs.size) return segs[docIdx + 1]
        val rootIdx = segs.indexOfFirst { it == "root" }
        if (rootIdx >= 0 && rootIdx + 1 < segs.size) return segs[rootIdx + 1] + ":"
        return uri.lastPathSegment
    }

    /**
     * 记住用户选的目录。
     *
     * 不同盒子的"文件选择器"给的地址长得不一样，这里全部兼容：
     *  - 标准 tree uri：content://…/tree/primary%3AMovies
     *  - 只给了 document uri：content://…/document/primary%3AMovies
     *  - 干脆给个 file:// 路径（山寨选择器）
     */
    fun saveRoot(context: Context, uri: Uri): Boolean {
        val prefs = Prefs.get(context)

        if (uri.scheme == "file") {
            val p = uri.path
            if (p.isNullOrBlank()) return false
            savePathRoot(context, p)
            return true
        }

        val isTree = runCatching {
            uri.pathSegments != null && uri.pathSegments.isNotEmpty() && uri.pathSegments[0] == "tree"
        }.getOrDefault(false)
        val docId = guessDocId(uri)
        val name = displayName(context, uri, docId) ?: docId ?: "本地目录"

        // 先要读权限，能要到写权限更好，要不到就算了（很多 U 盘是只读的）
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e2: Exception) {
                // 个别盒子不支持持久化，本次会话内仍然能用
                Log.w(TAG, "takePersistableUriPermission failed: ${uri}", e2)
            }
        }

        prefs.localTreeUri = uri.toString()
        prefs.localTreeName = name
        prefs.localRootDoc = docId ?: ""
        prefs.localIsTree = isTree
        Log.i(TAG, "saveRoot uri=$uri docId=$docId isTree=$isTree")
        return true
    }

    fun clearRoot(context: Context) {
        val p = Prefs.get(context)
        p.localTreeUri = ""
        p.localTreeName = ""
        p.localRootDoc = ""
        p.localIsTree = true
    }

    private fun displayName(context: Context, uri: Uri, docId: String?): String? {
        val tries = ArrayList<Uri>()
        if (docId != null) {
            runCatching { DocumentsContract.buildDocumentUriUsingTree(uri, docId) }
                .getOrNull()?.let { tries.add(it) }
            runCatching { DocumentsContract.buildDocumentUri(uri.authority ?: "", docId) }
                .getOrNull()?.let { tries.add(it) }
        }
        tries.add(uri)
        for (u in tries) {
            try {
                context.contentResolver.query(
                    u, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getString(0)
                        if (!n.isNullOrBlank()) return n
                    }
                }
            } catch (e: Exception) {
                // 试下一个
            }
        }
        return null
    }

    /**
     * 列目录。dirId 传 null 表示根目录。
     * 返回的 PanFile.path 存的是 documentId，播放时再由 uriOf() 换回 content:// 地址。
     */
    fun list(context: Context, dirId: String?): List<PanFile> {
        if (isPathMode(context)) return listByPath(dirId ?: pathRoot(context))
        // 兜底模式下拿到的条目本身就是绝对路径（/storage/...），直接按路径列
        if (!dirId.isNullOrEmpty() && dirId.startsWith("/")) return listByPath(dirId)
        val uri = rootUri(context) ?: return emptyList()
        val id = dirId ?: rootDocId(context) ?: return emptyList()
        val auth = uri.authority ?: return emptyList()

        // 两种拼法都备着：先按存下来的类型来，拿不到再试另一种
        val variants = ArrayList<Uri>()
        if (Prefs.get(context).localIsTree) {
            runCatching { DocumentsContract.buildChildDocumentsUriUsingTree(uri, id) }
                .getOrNull()?.let { variants.add(it) }
            runCatching { DocumentsContract.buildChildDocumentsUri(auth, id) }
                .getOrNull()?.let { variants.add(it) }
        } else {
            runCatching { DocumentsContract.buildChildDocumentsUri(auth, id) }
                .getOrNull()?.let { variants.add(it) }
            runCatching { DocumentsContract.buildChildDocumentsUriUsingTree(uri, id) }
                .getOrNull()?.let { variants.add(it) }
        }

        for (u in variants) {
            val rows = queryChildren(context, u)
            if (rows.isNotEmpty()) return rows
        }

        // 两套 SAF 拼法都是空的：有些选择器（模拟器的共享目录、杂牌盒子）只给了地址
        // 却不会真的按 documentId 列子项。这里把 docId 还原成真实路径再读一遍。
        pathOfDocId(uri, id)?.let { p ->
            val rows = listByPath(p)
            if (rows.isNotEmpty()) {
                Log.i(TAG, "SAF empty, fallback to path: $p (${rows.size} items)")
                return rows
            }
        }
        return emptyList()
    }

    /**
     * 把 documentId 还原成真实文件路径，只对内置存储/外接存储那类 provider 有效。
     *  primary:Movies              → /storage/emulated/0/Movies
     *  1A2B-3C4D:Movies            → /storage/1A2B-3C4D/Movies
     *  raw:/storage/emulated/0/a   → /storage/emulated/0/a
     */
    fun pathOfDocId(uri: Uri, docId: String): String? {
        if (docId.startsWith("/")) return docId
        val auth = uri.authority ?: ""
        if (auth.contains("downloads")) {
            if (docId.startsWith("raw:")) return docId.removePrefix("raw:")
            return null
        }
        if (!auth.contains("externalstorage") && !auth.contains("documents")) return null
        val vol = docId.substringBefore(':', "").ifBlank { return null }
        val rel = docId.substringAfter(':', "")
        val base = if (vol.equals("primary", true) || vol.equals("home", true)) {
            "/storage/emulated/0"
        } else {
            "/storage/$vol"
        }
        return if (rel.isBlank()) base else "$base/$rel"
    }

    /** 给用户看的"这个目录在哪"，用于空目录时的提示 */
    fun whereIs(context: Context, docId: String?): String {
        if (isPathMode(context)) return docId ?: pathRoot(context)
        val id = docId ?: rootDocId(context).orEmpty()
        val uri = rootUri(context)
        if (uri != null) pathOfDocId(uri, id)?.let { return it }
        return id
    }

    private fun queryChildren(context: Context, children: Uri): ArrayList<PanFile> {
        val out = ArrayList<PanFile>()
        try {
            context.contentResolver.query(children, PROJECTION, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    val size = if (c.isNull(3)) 0L else c.getLong(3)
                    val mtime = if (c.isNull(4)) 0L else c.getLong(4)
                    out.add(
                        PanFile(
                            fsId = 0L,
                            path = docId,
                            name = name,
                            isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                            size = size,
                            mtime = mtime
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "query children failed: $children", e)
        }
        return out
    }

    /** documentId -> 可播放的 content:// 地址 */
    fun uriOf(context: Context, docId: String): Uri? {
        if (isPathMode(context) || docId.startsWith("/")) {
            val f = File(docId)
            return if (f.exists()) Uri.fromFile(f) else null
        }
        val uri = rootUri(context) ?: return null
        return try {
            if (Prefs.get(context).localIsTree) {
                DocumentsContract.buildDocumentUriUsingTree(uri, docId)
            } else {
                DocumentsContract.buildDocumentUri(uri.authority ?: return null, docId)
            }
        } catch (e: Exception) {
            null
        }
    }

    /** 出问题时把真实地址打给用户看，方便定位是哪家的选择器 */
    fun rawUri(context: Context): String {
        val s = Prefs.get(context).localTreeUri
        return if (s.length > 90) s.take(90) + "…" else s
    }

    /** 兜底模式：直接读文件系统的目录 */
    private fun listByPath(dir: String): List<PanFile> {
        val d = File(dir)
        if (!d.isDirectory || !d.canRead()) {
            Log.w(TAG, "path not readable: $dir")
            return emptyList()
        }
        val out = ArrayList<PanFile>()
        d.listFiles()?.forEach { f ->
            if (f.name.startsWith(".")) return@forEach
            out.add(
                PanFile(
                    fsId = 0L,
                    path = f.absolutePath,
                    name = f.name,
                    isDir = f.isDirectory,
                    size = if (f.isFile) f.length() else 0L,
                    mtime = f.lastModified()
                )
            )
        }
        return out
    }

    fun isRoot(context: Context, docId: String): Boolean = docId == rootDocId(context)

    /**
     * 兜底：不管授权目录，直接在存储卡里扫一遍视频文件。
     * 用于"明明拷进来了却看不到"的场景（模拟器共享目录、选择器给假地址）。
     */
    fun scanVideos(maxDepth: Int = 4, limit: Int = 300): List<PanFile> {
        val roots = ArrayList<String>()
        roots.add("/storage/emulated/0")
        File("/storage").listFiles()?.forEach { f ->
            val n = f.name
            if (f.isDirectory && n != "emulated" && n != "self" && !n.startsWith(".")) {
                roots.add(f.absolutePath)
            }
        }
        val out = ArrayList<PanFile>()
        val deadline = System.currentTimeMillis() + 8000
        for (r in roots) {
            walk(File(r), 0, maxDepth, limit, deadline, out)
            if (out.size >= limit || System.currentTimeMillis() > deadline) break
        }
        out.sortWith(Comparator { a, b -> naturalCompare(a.path, b.path) })
        return out
    }

    private fun walk(
        dir: File, depth: Int, maxDepth: Int, limit: Int, deadline: Long, out: ArrayList<PanFile>
    ) {
        if (depth > maxDepth || out.size >= limit || System.currentTimeMillis() > deadline) return
        val children = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return
        for (f in children) {
            val n = f.name
            if (n.startsWith(".")) continue
            if (f.isDirectory) {
                if (n == "Android") continue
                walk(f, depth + 1, maxDepth, limit, deadline, out)
            } else {
                val p = PanFile(0L, f.absolutePath, n, false, f.length(), f.lastModified())
                if (p.isVideo()) {
                    out.add(p)
                    if (out.size >= limit) return
                }
            }
        }
    }

    /**
     * 扫一下常见的 U 盘挂载点，只用于给用户提示，
     * 真正授权仍然走系统目录选择器（U 盘在那种界面里会单独出现）。
     */
    fun usbVolumes(): List<String> {
        val out = ArrayList<String>()
        listOf("/storage", "/mnt/media_rw", "/mnt/usb", "/mnt/usb_storage").forEach { base ->
            val dir = File(base)
            if (!dir.isDirectory) return@forEach
            dir.listFiles()?.forEach { f ->
                val n = f.name
                if (f.isDirectory && n != "emulated" && n != "self" && !n.startsWith(".")) {
                    out.add(f.absolutePath)
                }
            }
        }
        return out.distinct()
    }

    /** 判断已选目录是不是在 U 盘上（用于首页文案） */
    fun looksLikeUsb(context: Context): Boolean {
        val name = rootName(context)
        if (name.isEmpty()) return false
        val vols = usbVolumes()
        return vols.any { v -> name.contains(v.substringAfterLast('/')) }
    }
}