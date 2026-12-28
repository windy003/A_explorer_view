package com.example.fileexplorer.fragment

import android.app.ProgressDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.example.fileexplorer.R
import com.example.fileexplorer.TextEditorActivity
import com.example.fileexplorer.adapter.FileListAdapter
import com.example.fileexplorer.model.FileItem
import com.example.fileexplorer.util.FileClipboard
import com.example.fileexplorer.util.PrefsManager
import com.example.fileexplorer.util.RecycleBinManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class FileBrowserFragment : Fragment() {

    var onDirChanged: ((folderName: String) -> Unit)? = null

    private lateinit var adapter: FileListAdapter
    private lateinit var tvPath: TextView
    private lateinit var fabPaste: FloatingActionButton
    private lateinit var selectionBar: LinearLayout
    private lateinit var tvSelectedCount: TextView
    private lateinit var btnRename: MaterialButton
    private lateinit var btnOpenWith: MaterialButton
    private lateinit var swipeRefresh: SwipeRefreshLayout

    private var currentDir: File = Environment.getExternalStorageDirectory()
    private var tabIndex: Int = 0

    companion object {
        private const val ARG_INDEX = "tab_index"
        fun newInstance(index: Int) = FileBrowserFragment().apply {
            arguments = Bundle().also { it.putInt(ARG_INDEX, index) }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_file_browser, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        tabIndex = arguments?.getInt(ARG_INDEX, 0) ?: 0

        // 恢复上次保存的路径
        val savedPath = PrefsManager.getTabPath(tabIndex)
        if (savedPath != null) {
            val savedDir = File(savedPath)
            if (savedDir.exists() && savedDir.isDirectory) {
                currentDir = savedDir
            }
        }

        tvPath = view.findViewById(R.id.tvPath)
        fabPaste = view.findViewById(R.id.fabPaste)
        selectionBar = view.findViewById(R.id.selectionBar)
        tvSelectedCount = view.findViewById(R.id.tvSelectedCount)
        btnRename = view.findViewById(R.id.btnRename)
        btnOpenWith = view.findViewById(R.id.btnOpenWith)
        swipeRefresh = view.findViewById(R.id.swipeRefresh)
        swipeRefresh.setOnRefreshListener {
            loadFiles()
            swipeRefresh.isRefreshing = false
        }

        view.findViewById<ImageButton>(R.id.btnUp).setOnClickListener { goBack() }
        view.findViewById<ImageButton>(R.id.btnHome).setOnClickListener {
            adapter.exitSelectionMode()
            hideSelectionBar()
            navigateTo(Environment.getExternalStorageDirectory())
        }

        val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerView)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())

        adapter = FileListAdapter(
            context = requireContext(),
            onItemClick = { item ->
                if (item.isDirectory) navigateTo(item.file)
                else openFile(item)
            },
            onItemLongClick = { _ -> showSelectionBar() },
            onSelectionChanged = { count ->
                tvSelectedCount.text = "已选 $count 项"
                // 重命名只在选中恰好 1 个时可用
                btnRename.visibility = if (count == 1) View.VISIBLE else View.GONE
                // “用...打开”仅对单个 mp4 / srt 文件显示
                val single = if (count == 1) adapter.getSelectedItems().firstOrNull() else null
                btnOpenWith.visibility =
                    if (single != null && (isMp4(single) || isSrt(single))) View.VISIBLE else View.GONE
                if (count == 0 && adapter.isSelectionMode) {
                    adapter.exitSelectionMode()
                    hideSelectionBar()
                }
            }
        )
        recyclerView.adapter = adapter

        view.findViewById<View>(R.id.btnSelectAll).setOnClickListener { adapter.selectAll() }
        view.findViewById<View>(R.id.btnOpenWith).setOnClickListener { doOpenWith() }
        view.findViewById<View>(R.id.btnRename).setOnClickListener { doRename() }
        view.findViewById<View>(R.id.btnCompress).setOnClickListener { doCompress() }
        view.findViewById<View>(R.id.btnCopy).setOnClickListener { doCopy() }
        view.findViewById<View>(R.id.btnCut).setOnClickListener { doCut() }
        view.findViewById<View>(R.id.btnDelete).setOnClickListener { doDelete() }
        view.findViewById<View>(R.id.btnCancel).setOnClickListener {
            adapter.exitSelectionMode()
            hideSelectionBar()
        }

        fabPaste.setOnClickListener { doPaste() }

        view.findViewById<ImageButton>(R.id.btnAdd).setOnClickListener { btn ->
            PopupMenu(requireContext(), btn).apply {
                menu.add(0, 1, 0, "新建文件夹")
                menu.add(0, 2, 1, "新建文件")
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> showCreateDialog(isFolder = true)
                        2 -> showCreateDialog(isFolder = false)
                    }
                    true
                }
                show()
            }
        }

        navigateTo(currentDir)
    }

    override fun onResume() {
        super.onResume()
        updatePasteFab()
    }

    fun navigateTo(dir: File) {
        if (!dir.exists() || !dir.isDirectory) {
            Toast.makeText(context, "目录不存在", Toast.LENGTH_SHORT).show()
            return
        }
        if (::adapter.isInitialized && adapter.isSelectionMode) {
            adapter.exitSelectionMode()
            hideSelectionBar()
        }
        currentDir = dir
        loadFiles()
        PrefsManager.saveTabPath(tabIndex, dir.absolutePath)
        updatePasteFab()
    }

    private fun loadFiles() {
        tvPath.text = currentDir.absolutePath
        onDirChanged?.invoke(currentDir.name)
        val files = currentDir.listFiles()
            ?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            ?.map { FileItem(it) }
            ?: emptyList()
        adapter.submitList(files)
    }

    fun canGoBack(): Boolean {
        if (adapter.isSelectionMode) return true
        val parent = currentDir.parentFile
        return parent != null && parent.isDirectory && parent.canRead()
    }

    fun goBack() {
        if (adapter.isSelectionMode) {
            adapter.exitSelectionMode()
            hideSelectionBar()
            return
        }
        // 返回文件系统的真实上层目录，不依赖本次会话的浏览历史
        val parent = currentDir.parentFile
        if (parent != null && parent.isDirectory && parent.canRead()) {
            currentDir = parent
            loadFiles()
            PrefsManager.saveTabPath(tabIndex, currentDir.absolutePath)
            updatePasteFab()
        } else {
            Toast.makeText(context, "已经是最上层目录", Toast.LENGTH_SHORT).show()
        }
    }

    fun getCurrentPath(): String = currentDir.absolutePath

    private fun showSelectionBar() {
        selectionBar.visibility = View.VISIBLE
        fabPaste.visibility = View.GONE
    }

    private fun hideSelectionBar() {
        selectionBar.visibility = View.GONE
        updatePasteFab()
    }

    private fun updatePasteFab() {
        if (!::fabPaste.isInitialized) return
        if (selectionBar.visibility == View.VISIBLE) return
        fabPaste.visibility = if (FileClipboard.hasContent) View.VISIBLE else View.GONE
    }

    // -------- 重命名 --------

    private fun doRename() {
        val selected = adapter.getSelectedItems().firstOrNull() ?: return
        val editText = EditText(requireContext()).apply {
            setText(selected.name)
            selectAll()
            setSingleLine()
        }
        val container = LinearLayout(requireContext()).apply {
            setPadding(48, 16, 48, 0)
            addView(editText)
        }
        AlertDialog.Builder(requireContext())
            .setTitle("重命名")
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                val newName = editText.text.toString().trim()
                if (newName.isEmpty()) {
                    Toast.makeText(context, "名称不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (newName == selected.name) return@setPositiveButton
                val dest = File(currentDir, newName)
                if (dest.exists()) {
                    Toast.makeText(context, "已存在同名文件", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (selected.file.renameTo(dest)) {
                    adapter.exitSelectionMode()
                    hideSelectionBar()
                    loadFiles()
                    Toast.makeText(context, "重命名成功", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "重命名失败", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
        editText.requestFocus()
    }

    // -------- 压缩 --------

    private fun doCompress() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) return

        val defaultName = if (selected.size == 1) selected[0].name else "archive"
        val editText = EditText(requireContext()).apply {
            setText("$defaultName.zip")
            selectAll()
            setSingleLine()
        }
        val container = LinearLayout(requireContext()).apply {
            setPadding(48, 16, 48, 0)
            addView(editText)
        }
        AlertDialog.Builder(requireContext())
            .setTitle("压缩为 ZIP")
            .setView(container)
            .setPositiveButton("压缩") { _, _ ->
                var zipName = editText.text.toString().trim()
                if (zipName.isEmpty()) zipName = "$defaultName.zip"
                if (!zipName.endsWith(".zip", ignoreCase = true)) zipName += ".zip"
                val destZip = File(currentDir, zipName)
                if (destZip.exists()) {
                    Toast.makeText(context, "同名压缩文件已存在", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                runZipAsync(selected.map { it.file }, destZip)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun runZipAsync(files: List<File>, destZip: File) {
        val progress = ProgressDialog(requireContext()).apply {
            setMessage("正在压缩...")
            setCancelable(false)
            show()
        }
        Thread {
            val error = runCatching {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(destZip))).use { zos ->
                    files.forEach { file ->
                        if (file.isDirectory) addDirToZip(zos, file, file.name)
                        else addFileToZip(zos, file, file.name)
                    }
                }
            }.exceptionOrNull()
            activity?.runOnUiThread {
                progress.dismiss()
                if (error == null) {
                    adapter.exitSelectionMode()
                    hideSelectionBar()
                    loadFiles()
                    Toast.makeText(context, "压缩完成：${destZip.name}", Toast.LENGTH_SHORT).show()
                } else {
                    destZip.delete()
                    Toast.makeText(context, "压缩失败：${error.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun addFileToZip(zos: ZipOutputStream, file: File, entryName: String) {
        zos.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { it.copyTo(zos) }
        zos.closeEntry()
    }

    private fun addDirToZip(zos: ZipOutputStream, dir: File, entryName: String) {
        zos.putNextEntry(ZipEntry("$entryName/"))
        zos.closeEntry()
        dir.listFiles()?.forEach { child ->
            val childEntry = "$entryName/${child.name}"
            if (child.isDirectory) addDirToZip(zos, child, childEntry)
            else addFileToZip(zos, child, childEntry)
        }
    }

    // -------- 解压 --------

    private fun openFile(item: FileItem) {
        if (isSrt(item)) {
            val saved = PrefsManager.getDefaultOpenApp("srt")
            if (saved != null) {
                val (pkg, cls) = saved
                if (pkg == requireContext().packageName && cls == TextEditorActivity::class.java.name) {
                    openInTextEditor(item.file)
                    return
                }
                if (openSrtWithBrowser(item.file, pkg, cls)) return
                PrefsManager.clearDefaultOpenApp("srt")
                Toast.makeText(context, "默认应用不可用，请重新选择打开方式", Toast.LENGTH_SHORT).show()
            }
            showTextOpenChooser(item)
            return
        }

        if (isEditableText(item.name)) {
            showTextOpenChooser(item)
            return
        }

        if (item.name.endsWith(".zip", ignoreCase = true)) {
            AlertDialog.Builder(requireContext())
                .setTitle(item.name)
                .setItems(arrayOf("解压到此处", "解压到同名文件夹")) { _, which ->
                    val destDir = when (which) {
                        0 -> currentDir
                        else -> File(currentDir, item.file.nameWithoutExtension)
                    }
                    runExtractAsync(item.file, destDir)
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }

        if (isMp4(item)) {
            val saved = PrefsManager.getDefaultOpenApp("mp4")
            if (saved != null && openWithApp(item.file, saved.first, saved.second)) return
        }

        val mime = getMimeType(item.name)
        if (mime == null) {
            Toast.makeText(context, "不支持的文件类型", Toast.LENGTH_SHORT).show()
            return
        }
        viewWithOtherApp(item.file, mime)
    }

    // -------- mp4 默认打开应用 --------

    private fun isMp4(item: FileItem): Boolean =
        !item.isDirectory && item.name.endsWith(".mp4", ignoreCase = true)

    private fun isSrt(item: FileItem): Boolean =
        !item.isDirectory && item.name.endsWith(".srt", ignoreCase = true)

    /** 长按选中单个 mp4 / srt 后选择默认打开应用，之后单击该类型文件直接用它打开 */
    private fun doOpenWith() {
        val item = adapter.getSelectedItems().firstOrNull() ?: return
        if (isSrt(item)) {
            // 显示现有的文本打开方式选择界面，选择结果保存为 srt 默认打开方式
            showTextOpenChooser(item, saveSrtDefault = true)
            return
        }
        if (!isMp4(item)) return

        val uri = try {
            FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                item.file
            )
        } catch (e: IllegalArgumentException) {
            Toast.makeText(context, "无法读取该文件", Toast.LENGTH_SHORT).show()
            return
        }

        val pm = requireContext().packageManager
        val ownPackage = requireContext().packageName
        val apps = LinkedHashMap<String, ResolveInfo>()
        val probe = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
        pm.queryIntentActivities(probe, 0).forEach { info ->
            val pkg = info.activityInfo.packageName
            if (pkg != ownPackage && pkg !in apps) apps[pkg] = info
        }
        if (apps.isEmpty()) {
            Toast.makeText(context, "未找到可以打开此文件的应用", Toast.LENGTH_SHORT).show()
            return
        }

        val list = apps.values.toList()
        val labels = list.map { it.loadLabel(pm).toString() }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("选择默认打开 mp4 的应用")
            .setItems(labels) { _, which ->
                val info = list[which].activityInfo
                PrefsManager.saveDefaultOpenApp("mp4", info.packageName, info.name)
                adapter.exitSelectionMode()
                hideSelectionBar()
                Toast.makeText(context, "已设为默认，单击 mp4 文件即可用它打开", Toast.LENGTH_SHORT).show()
                openWithApp(item.file, info.packageName, info.name)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openWithApp(file: File, packageName: String, className: String): Boolean {
        val uri = try {
            FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                file
            )
        } catch (e: IllegalArgumentException) {
            Toast.makeText(context, "无法读取该文件", Toast.LENGTH_SHORT).show()
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            setClassName(packageName, className)
        }
        return try {
            startActivity(intent)
            true
        } catch (e: Exception) {
            PrefsManager.clearDefaultOpenApp("mp4")
            Toast.makeText(context, "默认应用不可用，请重新选择打开方式", Toast.LENGTH_SHORT).show()
            false
        }
    }

    // -------- 文本文件打开方式 --------

    private fun openInTextEditor(file: File) {
        startActivity(Intent(requireContext(), TextEditorActivity::class.java).apply {
            putExtra(TextEditorActivity.EXTRA_PATH, file.absolutePath)
        })
    }

    private fun showTextOpenChooser(item: FileItem, saveSrtDefault: Boolean = isSrt(item)) {
        AlertDialog.Builder(requireContext())
            .setTitle(item.name)
            .setItems(arrayOf("用内置编辑器打开", "用浏览器打开")) { _, which ->
                when (which) {
                    0 -> {
                        if (saveSrtDefault) {
                            PrefsManager.saveDefaultOpenApp(
                                "srt",
                                requireContext().packageName,
                                TextEditorActivity::class.java.name
                            )
                            adapter.exitSelectionMode()
                            hideSelectionBar()
                        }
                        openInTextEditor(item.file)
                    }
                    else -> openInBrowser(item.file, saveBrowserAsDefault = saveSrtDefault)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 浏览器会按文件名后缀决定“直接显示”还是“下载”（例如 .srt 可能被当成下载），
     * 而 content:// URI 的下载通常会因权限问题失败。因此非 .txt 文件先在缓存目录
     * 生成一个 .txt 副本再分享，保证浏览器像打开 txt 一样直接显示内容。
     */
    private fun toBrowserViewableFile(file: File): File? {
        if (file.name.endsWith(".txt", ignoreCase = true)) return file
        return try {
            val dir = File(requireContext().cacheDir, "browser_preview")
            dir.mkdirs()
            val dest = File(dir, "${file.name}.txt")
            file.copyTo(dest, overwrite = true)
            dest
        } catch (e: Exception) {
            Toast.makeText(context, "无法读取该文件：${e.message}", Toast.LENGTH_SHORT).show()
            null
        }
    }

    /** 使用已保存的默认浏览器打开 srt 文件，失败时返回 false */
    private fun openSrtWithBrowser(sourceFile: File, packageName: String, className: String): Boolean {
        val file = toBrowserViewableFile(sourceFile) ?: return false
        val uri = try {
            FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                file
            )
        } catch (e: IllegalArgumentException) {
            Toast.makeText(context, "无法读取该文件", Toast.LENGTH_SHORT).show()
            return false
        }
        return launchInBrowser(uri, packageName, className)
    }

    private fun launchInBrowser(uri: Uri, packageName: String, className: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "text/plain")
            // 在浏览器自己的任务栈中打开，避免占用 explorer 的任务
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            setClassName(packageName, className)
        }
        return try {
            startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "该浏览器无法打开此文件", Toast.LENGTH_SHORT).show()
            false
        } catch (e: Exception) {
            false
        }
    }

    /** 列出手机上安装的所有浏览器供用户选择；找不到浏览器时退回系统应用选择器 */
    private fun openInBrowser(sourceFile: File, saveBrowserAsDefault: Boolean = false) {
        val file = toBrowserViewableFile(sourceFile) ?: return
        val uri = try {
            FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                file
            )
        } catch (e: IllegalArgumentException) {
            Toast.makeText(context, "无法读取该文件", Toast.LENGTH_SHORT).show()
            return
        }
        val pm = requireContext().packageManager
        val browsers = getInstalledBrowsers()

        if (browsers.isEmpty()) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/plain")
                // 在浏览器自己的任务栈中打开，避免占用 explorer 的任务
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(intent, "选择应用打开"))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(context, "未找到可以打开此文件的应用", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val labels = browsers.map { it.loadLabel(pm).toString() }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("选择浏览器")
            .setItems(labels) { _, which ->
                val info = browsers[which].activityInfo
                if (saveBrowserAsDefault) {
                    PrefsManager.saveDefaultOpenApp("srt", info.packageName, info.name)
                    adapter.exitSelectionMode()
                    hideSelectionBar()
                }
                launchInBrowser(uri, info.packageName, info.name)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 查询手机上安装的所有浏览器（按包名去重） */
    private fun getInstalledBrowsers(): List<ResolveInfo> {
        val pm = requireContext().packageManager
        val ownPackage = requireContext().packageName
        val browsers = LinkedHashMap<String, ResolveInfo>()

        fun addAll(intent: Intent) {
            pm.queryIntentActivities(intent, 0).forEach { info ->
                val pkg = info.activityInfo.packageName
                if (pkg != ownPackage && pkg !in browsers) browsers[pkg] = info
            }
        }

        // 先收能处理网页链接的应用（优先使用其 VIEW 入口来启动）
        listOf("http", "https").forEach { scheme ->
            val uri = Uri.parse("$scheme://www.example.com")
            addAll(Intent(Intent.ACTION_VIEW, uri))
            addAll(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        }
        // 再补充声明了“浏览器应用”分类的应用（部分浏览器没有 http/https 过滤器）
        addAll(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER))
        return browsers.values.toList()
    }

    private fun viewWithOtherApp(file: File, mime: String) {
        try {
            val uri = FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            // APK 安装不能用 createChooser，否则 URI 权限无法传递给包安装程序
            if (mime == "application/vnd.android.package-archive") {
                startActivity(intent)
            } else {
                startActivity(Intent.createChooser(intent, "选择应用打开"))
            }
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "未找到可以打开此文件的应用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isEditableText(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "txt", "log", "md", "csv", "json", "xml", "srt",
            "java", "kt", "py", "c", "cpp", "h", "js", "css"
        )
    }

    private fun getMimeType(fileName: String): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            // 图片
            "jpg", "jpeg" -> "image/jpeg"
            "png"         -> "image/png"
            "gif"         -> "image/gif"
            "bmp"         -> "image/bmp"
            "webp"        -> "image/webp"
            "svg"         -> "image/svg+xml"
            // 视频
            "mp4"         -> "video/mp4"
            "mkv"         -> "video/x-matroska"
            "avi"         -> "video/x-msvideo"
            "mov"         -> "video/quicktime"
            "wmv"         -> "video/x-ms-wmv"
            "flv"         -> "video/x-flv"
            "3gp"         -> "video/3gpp"
            "webm"        -> "video/webm"
            // 音频
            "mp3"         -> "audio/mpeg"
            "wav"         -> "audio/x-wav"
            "flac"        -> "audio/flac"
            "aac"         -> "audio/aac"
            "ogg"         -> "audio/ogg"
            "m4a"         -> "audio/mp4"
            "wma"         -> "audio/x-ms-wma"
            "opus"        -> "audio/opus"
            // 文本
            "txt", "log", "md", "csv", "srt"   -> "text/plain"
            "html", "htm"                       -> "text/html"
            "mht", "mhtml"                       -> "multipart/related"
            "xml"                               -> "text/xml"
            "json"                              -> "application/json"
            "js"                                -> "text/javascript"
            "css"                               -> "text/css"
            "java", "kt", "py", "c", "cpp", "h" -> "text/plain"
            // PDF
            "pdf"         -> "application/pdf"
            // Office
            "doc"         -> "application/msword"
            "docx"        -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls"         -> "application/vnd.ms-excel"
            "xlsx"        -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt"         -> "application/vnd.ms-powerpoint"
            "pptx"        -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            // APK
            "apk"         -> "application/vnd.android.package-archive"
            else          -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun runExtractAsync(zipFile: File, destDir: File) {
        val progress = ProgressDialog(requireContext()).apply {
            setMessage("正在解压...")
            setCancelable(false)
            show()
        }
        Thread {
            val error = runCatching {
                destDir.mkdirs()
                ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val dest = File(destDir, entry.name)
                        if (entry.isDirectory) {
                            dest.mkdirs()
                        } else {
                            dest.parentFile?.mkdirs()
                            BufferedOutputStream(FileOutputStream(dest)).use { zis.copyTo(it) }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }.exceptionOrNull()
            activity?.runOnUiThread {
                progress.dismiss()
                if (error == null) {
                    loadFiles()
                    Toast.makeText(context, "解压完成", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "解压失败：${error.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    // -------- 其他操作 --------

    private fun doCopy() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) return
        FileClipboard.copy(selected.map { it.file })
        adapter.exitSelectionMode()
        hideSelectionBar()
        Toast.makeText(context, "已复制 ${selected.size} 个文件", Toast.LENGTH_SHORT).show()
    }

    private fun doCut() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) return
        FileClipboard.cut(selected.map { it.file })
        adapter.exitSelectionMode()
        hideSelectionBar()
        Toast.makeText(context, "已剪切 ${selected.size} 个文件", Toast.LENGTH_SHORT).show()
    }

    private fun doPaste() {
        val msg = FileClipboard.pasteInto(currentDir)
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        loadFiles()
        updatePasteFab()
    }

    private fun doDelete() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) return
        AlertDialog.Builder(requireContext())
            .setTitle("确认删除")
            .setMessage("将 ${selected.size} 个文件移入回收站？3 天后将自动彻底清除。")
            .setPositiveButton("删除") { _, _ ->
                var ok = 0; var fail = 0
                selected.forEach { item ->
                    if (RecycleBinManager.moveToRecycleBin(requireContext(), item.file)) ok++ else fail++
                }
                Toast.makeText(context, "已移入回收站 $ok 个，失败 $fail 个", Toast.LENGTH_SHORT).show()
                adapter.exitSelectionMode()
                hideSelectionBar()
                loadFiles()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCreateDialog(isFolder: Boolean) {
        val title = if (isFolder) "新建文件夹" else "新建文件"
        val editText = EditText(requireContext()).apply {
            hint = if (isFolder) "文件夹名称" else "文件名称"
            setSingleLine()
        }
        val container = LinearLayout(requireContext()).apply {
            setPadding(48, 16, 48, 0)
            addView(editText)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setView(container)
            .setPositiveButton("创建") { _, _ ->
                val name = editText.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(context, "名称不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val target = File(currentDir, name)
                if (target.exists()) {
                    Toast.makeText(context, "已存在同名文件", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val success = if (isFolder) target.mkdirs()
                             else runCatching { target.createNewFile() }.getOrDefault(false)
                if (success) {
                    loadFiles()
                    Toast.makeText(context, "$title 成功", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "创建失败，请检查权限", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
        editText.requestFocus()
    }
}
