package com.myapp.mybtshare;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 把系统分享 / 文件选择器给的 Uri 展开成待发文件列表。
 *
 * 支持三种来源：
 * - 普通文件 content:// —— 立即复制到 App 私有缓存（临时 Uri 读权限不能拖到后台服务再读）；
 * - file:// 目录 —— 直接引用原文件，不复制（大文件夹省时省空间），递归展开子目录；
 * - SAF tree / document 目录（ACTION_OPEN_DOCUMENT_TREE、文件管理器分享文件夹）——
 *   用 DocumentsContract 枚举子文档，文件复制到缓存的镜像目录结构里，递归展开子目录。
 *
 * 目录结构通过「相对路径」随文件一起发送，例如「照片/2024/a.jpg」，
 * 对端据此在 Download/mybtshare 下自动创建同名子目录；空目录也会作为目录条目发送。
 */
public final class ShareStager {

    public static final class Result {
        public final ArrayList<String> paths = new ArrayList<>();
        /** 相对路径（文件夹内文件）或显示名（单文件）。 */
        public final ArrayList<String> names = new ArrayList<>();
        /** 空 / 读不到的目录，只在对端创建目录。 */
        public final ArrayList<String> dirs = new ArrayList<>();
        /** 顶层文件夹名，用于生成 Toast / 日志里的友好标签。 */
        public final ArrayList<String> folderNames = new ArrayList<>();
        /** 例如「照片（12 个文件）」；纯文件分享时为空串。 */
        public String label = "";

        public boolean empty() {
            return paths.isEmpty() && dirs.isEmpty();
        }

        public int size() {
            return paths.size();
        }

        public int folderCount() {
            return folderNames.size();
        }

        /** Toast 里的对象描述。 */
        public String describe() {
            return label.isEmpty() ? size() + " 个文件" : "文件夹 " + label;
        }
    }

    private static final String[] DOC_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
    };

    private static final class Child {
        /** 子文档的 COLUMN_DOCUMENT_ID，配合顶层 tree Uri 构造子文档/子列表 Uri。 */
        final String id;
        final String name;
        final String mime;

        Child(String i, String n, String m) {
            id = i;
            name = n;
            mime = m == null ? "" : m;
        }
    }

    private ShareStager() {
    }

    public static Result stage(Context c, List<Uri> uris) {
        Result r = new Result();
        File cache = new File(c.getCacheDir(), "shared");
        if (!cache.exists()) {
            cache.mkdirs();
        }
        if (uris != null) {
            for (Uri u : uris) {
                if (r.paths.size() + r.dirs.size() >= BtConst.MAX_FOLDER_ENTRIES) {
                    Bus.log("已达到单次发送上限 " + BtConst.MAX_FOLDER_ENTRIES + " 项，其余忽略");
                    break;
                }
                stageUri(c, u, "", r, cache, 0);
            }
        }
        buildLabel(r);
        return r;
    }

    public static Intent buildIntent(Context c, Result r) {
        return new Intent(c, TransferService.class)
                .setAction(BtConst.ACTION_ENQUEUE)
                .putStringArrayListExtra(BtConst.EXTRA_PATHS, r.paths)
                .putStringArrayListExtra(BtConst.EXTRA_NAMES, r.names)
                .putStringArrayListExtra(BtConst.EXTRA_DIR_PATHS, r.dirs)
                .putExtra(BtConst.EXTRA_LABEL, r.label);
    }

    /* ------------------------------------------------------------------ */
    /* 单个 Uri：判断是文件还是文件夹                                       */
    /* ------------------------------------------------------------------ */

    private static void stageUri(Context c, Uri u, String prefix, Result r, File cache, int depth) {
        if (u == null || depth > BtConst.MAX_FOLDER_DEPTH) {
            return;
        }
        try {
            if ("file".equalsIgnoreCase(u.getScheme())) {
                File f = new File(u.getPath());
                if (f.isDirectory()) {
                    stageJavaDir(f, prefix, r, depth);
                    return;
                }
                if (f.isFile()) {
                    String rel = combine(prefix, FileFramer.safeName(f.getName()));
                    r.paths.add(f.getAbsolutePath());
                    r.names.add(rel);
                    return;
                }
            }
            if (isDirectoryUri(c, u)) {
                String docId = documentId(c, u);
                if (docId == null) {
                    Bus.log("无法识别文件夹 Uri：" + u);
                    r.dirs.add(combine(prefix, FileFramer.safeName(queryName(c, u))));
                    return;
                }
                stageDocumentDir(c, u, docId, queryName(c, u), prefix, r, cache, depth);
                return;
            }
            // 普通文件：复制到私有缓存，保证后台服务随时能读
            String rel = combine(prefix, FileFramer.safeName(queryName(c, u)));
            File dst = mirrorFile(cache, rel);
            try {
                copy(c, u, dst);
                r.paths.add(dst.getAbsolutePath());
                r.names.add(rel);
            } catch (Exception e) {
                dst.delete();
                Bus.log("暂存文件失败：" + rel + " / " + e.getMessage());
            }
        } catch (Exception e) {
            Bus.log("暂存分享内容失败：" + u + " / " + e.getMessage());
        }
    }

    /** file:// 目录：直接引用原文件，递归展开。 */
    private static void stageJavaDir(File dir, String prefix, Result r, int depth) {
        if (depth > BtConst.MAX_FOLDER_DEPTH) {
            Bus.log("目录层级超过 " + BtConst.MAX_FOLDER_DEPTH + " 层，已跳过：" + dir.getName());
            return;
        }
        String base = combine(prefix, FileFramer.safeName(dir.getName()));
        if (prefix.isEmpty()) {
            r.folderNames.add(FileFramer.leaf(base));   // 只记顶层文件夹，子目录不进 Toast 标签
        }
        File[] children = dir.listFiles();
        if (children == null) {
            Bus.log("无法读取文件夹（无权限）：" + dir.getAbsolutePath());
            r.dirs.add(base);
            return;
        }
        Arrays.sort(children, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        if (children.length == 0) {
            r.dirs.add(base);   // 空文件夹也要在对端建出来
            return;
        }
        for (File ch : children) {
            if (r.paths.size() + r.dirs.size() >= BtConst.MAX_FOLDER_ENTRIES) {
                Bus.log("已达到单次发送上限 " + BtConst.MAX_FOLDER_ENTRIES + " 项，其余忽略");
                return;
            }
            if (ch.isDirectory()) {
                stageJavaDir(ch, base, r, depth + 1);
            } else if (ch.isFile()) {
                r.paths.add(ch.getAbsolutePath());
                r.names.add(combine(base, FileFramer.safeName(ch.getName())));
            }
        }
    }

    /**
     * SAF tree / document 目录：始终用顶层 baseUri + 子文档 id 枚举，
     * 这样 tree URI 的读权限能一路带到所有子目录（用普通 children Uri 会丢权限）。
     */
    private static void stageDocumentDir(Context c, Uri baseUri, String docId, String dirName,
                                         String prefix, Result r, File cache, int depth) {
        if (depth > BtConst.MAX_FOLDER_DEPTH) {
            Bus.log("目录层级超过 " + BtConst.MAX_FOLDER_DEPTH + " 层，已跳过：" + dirName);
            return;
        }
        String base = combine(prefix, FileFramer.safeName(dirName));
        if (prefix.isEmpty()) {
            r.folderNames.add(FileFramer.leaf(base));
        }
        List<Child> children = listChildren(c, baseUri, docId);
        if (children == null || children.isEmpty()) {
            if (children == null) {
                Bus.log("无法枚举文件夹内容：" + base);
            }
            r.dirs.add(base);
            return;
        }
        for (Child ch : children) {
            if (r.paths.size() + r.dirs.size() >= BtConst.MAX_FOLDER_ENTRIES) {
                Bus.log("已达到单次发送上限 " + BtConst.MAX_FOLDER_ENTRIES + " 项，其余忽略");
                return;
            }
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(ch.mime)) {
                stageDocumentDir(c, baseUri, ch.id, ch.name, base, r, cache, depth + 1);
                continue;
            }
            String rel = combine(base, FileFramer.safeName(ch.name));
            File dst = mirrorFile(cache, rel);
            try {
                copyChild(c, baseUri, ch.id, dst);
                r.paths.add(dst.getAbsolutePath());
                r.names.add(rel);
            } catch (Exception e) {
                dst.delete();
                Bus.log("跳过无法读取的文件：" + rel + " / " + e.getMessage());
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* 目录识别 / 子文档枚举                                                */
    /* ------------------------------------------------------------------ */

    private static boolean isDirectoryUri(Context c, Uri u) {
        String scheme = u.getScheme();
        if ("file".equalsIgnoreCase(scheme)) {
            return new File(u.getPath()).isDirectory();
        }
        if (!"content".equalsIgnoreCase(scheme)) {
            return false;
        }
        try {
            if (DocumentsContract.isTreeUri(u)) {
                return true;   // ACTION_OPEN_DOCUMENT_TREE 返回的必然是目录
            }
            ContentResolver cr = c.getContentResolver();
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(cr.getType(u))) {
                return true;
            }
            Cursor cur = cr.query(u,
                    new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE},
                    null, null, null);
            if (cur != null) {
                try {
                    if (cur.moveToFirst()) {
                        int i = cur.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                        if (i >= 0 && DocumentsContract.Document.MIME_TYPE_DIR.equals(
                                cur.getString(i))) {
                            return true;
                        }
                    }
                } finally {
                    cur.close();
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static List<Child> listChildren(Context c, Uri baseUri, String parentId) {
        if (parentId == null) {
            return null;
        }
        // 优先用 tree 形式（继承 ACTION_OPEN_DOCUMENT_TREE 的读权限），
        // 失败再退普通 children Uri（应付第三方文件管理器分享来的 document Uri）。
        List<Uri> candidates = new ArrayList<>();
        try {
            candidates.add(DocumentsContract.buildChildDocumentsUriUsingTree(baseUri, parentId));
        } catch (Exception ignored) {
        }
        try {
            candidates.add(DocumentsContract.buildChildDocumentsUri(
                    baseUri.getAuthority(), parentId));
        } catch (Exception ignored) {
        }
        for (Uri childrenUri : candidates) {
            Cursor cur = null;
            try {
                cur = c.getContentResolver().query(childrenUri, DOC_PROJECTION,
                        null, null, null);
                if (cur == null) {
                    continue;
                }
                List<Child> out = new ArrayList<>();
                int iId = cur.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int iName = cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int iMime = cur.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                while (cur.moveToNext()) {
                    String id = iId >= 0 ? cur.getString(iId) : null;
                    if (id == null) {
                        continue;
                    }
                    String name = iName >= 0 ? cur.getString(iName) : id;
                    String mime = iMime >= 0 ? cur.getString(iMime) : "";
                    out.add(new Child(id, name == null ? id : name, mime));
                }
                return out;
            } catch (Exception ignored) {
                // 换下一个候选 Uri 重试
            } finally {
                if (cur != null) {
                    cur.close();
                }
            }
        }
        Bus.log("枚举目录失败：" + baseUri);
        return null;
    }

    /** 顶层目录的 document id（tree Uri 用 getTreeDocumentId，普通 document Uri 用 getDocumentId）。 */
    private static String documentId(Context c, Uri u) {
        try {
            if (DocumentsContract.isTreeUri(u)) {
                return DocumentsContract.getTreeDocumentId(u);
            }
            if (DocumentsContract.isDocumentUri(c, u)) {
                return DocumentsContract.getDocumentId(u);
            }
        } catch (Exception ignored) {
        }
        return u.getLastPathSegment();
    }

    /** 用 tree Uri + 子文档 id 打开子文件；失败退回普通 document Uri。 */
    private static void copyChild(Context c, Uri baseUri, String id, File dst) throws IOException {
        List<Uri> uris = new ArrayList<>();
        try {
            uris.add(DocumentsContract.buildDocumentUriUsingTree(baseUri, id));
        } catch (Exception ignored) {
        }
        try {
            uris.add(DocumentsContract.buildDocumentUri(baseUri.getAuthority(), id));
        } catch (Exception ignored) {
        }
        IOException last = null;
        for (Uri u : uris) {
            try {
                copy(c, u, dst);
                return;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last == null ? new IOException("无法打开子文件") : last;
    }

    /* ------------------------------------------------------------------ */
    /* 工具                                                                */
    /* ------------------------------------------------------------------ */

    /** 拼接相对路径，prefix 已安全化过，name 再单独安全化一次。 */
    private static String combine(String prefix, String name) {
        String safe = FileFramer.safeName(name);
        return prefix == null || prefix.isEmpty() ? safe : prefix + "/" + safe;
    }

    /** 缓存里按相对路径建镜像目录；同名加序号，只影响缓存文件名，不改变发送用的相对路径。 */
    private static File mirrorFile(File cache, String rel) {
        File dst = new File(cache, rel);
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        return FileFramer.uniqueFile(parent == null ? cache : parent, dst.getName());
    }

    private static void copy(Context c, Uri u, File dst) throws IOException {
        try (InputStream in = c.getContentResolver().openInputStream(u);
             OutputStream os = new FileOutputStream(dst)) {
            if (in == null) {
                throw new IOException("无法打开分享内容");
            }
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        }
    }

    private static String queryName(Context c, Uri u) {
        // tree URI 通常查不到 OpenableColumns，用 tree document id 的最后一段当文件夹名
        try {
            if (DocumentsContract.isTreeUri(u)) {
                String id = DocumentsContract.getTreeDocumentId(u);
                if (id != null) {
                    int colon = id.indexOf(':');
                    String p = colon >= 0 ? id.substring(colon + 1) : id;
                    String leaf = new File(p).getName();
                    if (!leaf.isEmpty() && !"/".equals(leaf)) {
                        return leaf;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(u, null, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                int i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String n = cur.getString(i);
                    if (n != null && !n.isEmpty()) {
                        return n;
                    }
                }
                i = cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                if (i >= 0) {
                    String n = cur.getString(i);
                    if (n != null && !n.isEmpty()) {
                        return n;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cur != null) {
                cur.close();
            }
        }
        String seg = u.getLastPathSegment();
        return seg == null ? "shared_file" : seg;
    }

    private static void buildLabel(Result r) {
        if (r.folderNames.isEmpty()) {
            r.label = "";
            return;
        }
        StringBuilder sb = new StringBuilder();
        int show = Math.min(r.folderNames.size(), 2);
        for (int i = 0; i < show; i++) {
            if (i > 0) {
                sb.append("、");
            }
            sb.append(r.folderNames.get(i));
        }
        if (r.folderNames.size() > show) {
            sb.append(" 等 ").append(r.folderNames.size()).append(" 个文件夹");
        }
        sb.append("（").append(r.paths.size()).append(" 个文件）");
        r.label = sb.toString();
    }
}
