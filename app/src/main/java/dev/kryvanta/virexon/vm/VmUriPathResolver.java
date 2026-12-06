// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package dev.kryvanta.virexon.vm;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Resolves single-file SAF Document URIs (including Android 11+ MediaStore/Downloads `msf:` IDs)
 * to local filesystem paths usable directly by QEMU.
 */
public final class VmUriPathResolver {

    private static final String AUTH_EXTERNAL_STORAGE = "com.android.externalstorage.documents";
    private static final String AUTH_DOWNLOADS = "com.android.providers.downloads.documents";
    private static final String AUTH_MEDIA = "com.android.providers.media.documents";

    private VmUriPathResolver() {}

    public static String resolveLocalPath(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        String scheme = uri.getScheme();
        if ("file".equalsIgnoreCase(scheme)) {
            return uri.getPath();
        }
        if (!"content".equalsIgnoreCase(scheme)) {
            return null;
        }

        if (DocumentsContract.isDocumentUri(context, uri)) {
            String authority = uri.getAuthority();
            String docId;
            try {
                docId = DocumentsContract.getDocumentId(uri);
            } catch (IllegalArgumentException ignored) {
                docId = null;
            }
            if (docId != null) {
                if (AUTH_EXTERNAL_STORAGE.equals(authority)) {
                    String resolved = resolveExternalStorageDocId(
                            docId, Environment.getExternalStorageDirectory().getAbsolutePath());
                    if (resolved != null) {
                        return resolved;
                    }
                } else if (AUTH_DOWNLOADS.equals(authority)) {
                    String raw = resolveDownloadsDocId(docId);
                    if (raw != null) {
                        return raw;
                    }
                    String mediaId = extractTrailingNumericId(docId);
                    if (mediaId != null) {
                        Uri queryUri = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                                ? MediaStore.Downloads.EXTERNAL_CONTENT_URI
                                : MediaStore.Files.getContentUri("external");
                        String path = queryDataColumn(context.getContentResolver(), queryUri,
                                "_id=?", new String[]{mediaId});
                        if (path != null) {
                            return path;
                        }
                    }
                } else if (AUTH_MEDIA.equals(authority)) {
                    String[] parts = docId.split(":", 2);
                    if (parts.length == 2) {
                        Uri queryUri = MediaStore.Files.getContentUri("external");
                        String path = queryDataColumn(context.getContentResolver(), queryUri,
                                "_id=?", new String[]{parts[1]});
                        if (path != null) {
                            return path;
                        }
                    }
                }
            }
        }

        String direct = queryDataColumn(context.getContentResolver(), uri, null, null);
        if (direct != null) {
            return direct;
        }

        DisplayMeta meta = queryDisplayMeta(context.getContentResolver(), uri);
        if (meta != null && meta.name != null && !meta.name.isEmpty()) {
            File[] candidates = new File[]{
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    Environment.getExternalStorageDirectory(),
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            };
            return resolveByDisplayName(meta.name, meta.size, candidates);
        }
        return null;
    }

    public static String resolveExternalStorageDocId(String docId, String externalRoot) {
        if (docId == null || externalRoot == null) {
            return null;
        }
        String decoded = decodeUtf8(docId);
        int colon = decoded.indexOf(':');
        String type = colon >= 0 ? decoded.substring(0, colon) : decoded;
        String rel = colon >= 0 ? decoded.substring(colon + 1) : "";
        String cleanRoot = externalRoot.endsWith("/")
                ? externalRoot.substring(0, externalRoot.length() - 1)
                : externalRoot;
        String cleanRel = rel.startsWith("/") ? rel.substring(1) : rel;

        if ("primary".equalsIgnoreCase(type)) {
            return cleanRel.isEmpty() ? cleanRoot : cleanRoot + "/" + cleanRel;
        }
        if ("home".equalsIgnoreCase(type)) {
            return cleanRel.isEmpty() ? cleanRoot + "/Documents" : cleanRoot + "/Documents/" + cleanRel;
        }
        if (!type.isEmpty()) {
            return cleanRel.isEmpty() ? "/storage/" + type : "/storage/" + type + "/" + cleanRel;
        }
        return null;
    }

    public static String resolveDownloadsDocId(String docId) {
        if (docId == null) {
            return null;
        }
        String decoded = decodeUtf8(docId);
        if (decoded.startsWith("raw:")) {
            String path = decoded.substring(4);
            return path.isEmpty() ? null : path;
        }
        return null;
    }

    public static String resolveByDisplayName(String displayName, long expectedSize, File[] candidateDirs) {
        if (displayName == null || displayName.isEmpty() || candidateDirs == null) {
            return null;
        }
        File nameMatchFallback = null;
        for (File dir : candidateDirs) {
            if (dir == null || !dir.isDirectory()) {
                continue;
            }
            File direct = new File(dir, displayName);
            if (direct.isFile()) {
                if (expectedSize <= 0 || direct.length() == expectedSize) {
                    return direct.getAbsolutePath();
                }
                if (nameMatchFallback == null) {
                    nameMatchFallback = direct;
                }
            }
        }
        return nameMatchFallback != null ? nameMatchFallback.getAbsolutePath() : null;
    }

    private static String extractTrailingNumericId(String docId) {
        int colon = docId.indexOf(':');
        String id = colon >= 0 ? docId.substring(colon + 1) : docId;
        for (int i = 0; i < id.length(); i++) {
            if (!Character.isDigit(id.charAt(i))) {
                return null;
            }
        }
        return id.isEmpty() ? null : id;
    }

    private static String decodeUtf8(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
            return value;
        }
    }

    private static String queryDataColumn(
            ContentResolver resolver,
            Uri uri,
            String selection,
            String[] selectionArgs
    ) {
        try (Cursor cursor = resolver.query(uri, new String[]{"_data"}, selection, selectionArgs, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex("_data");
                if (idx >= 0) {
                    String path = cursor.getString(idx);
                    if (path != null && !path.isEmpty()) {
                        return path;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static DisplayMeta queryDisplayMeta(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(
                uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null,
                null,
                null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                String name = nameIdx >= 0 ? cursor.getString(nameIdx) : null;
                long size = sizeIdx >= 0 && !cursor.isNull(sizeIdx) ? cursor.getLong(sizeIdx) : -1L;
                return new DisplayMeta(name, size);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static final class DisplayMeta {
        final String name;
        final long size;

        DisplayMeta(String name, long size) {
            this.name = name;
            this.size = size;
        }
    }
}
