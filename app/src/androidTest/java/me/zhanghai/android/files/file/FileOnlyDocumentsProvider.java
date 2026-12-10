package me.zhanghai.android.files.file;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** A provider with individual documents and no implementation of isChildDocument. */
public class FileOnlyDocumentsProvider extends DocumentsProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        return row(projection, Map.of(
                Root.COLUMN_ROOT_ID, "root", Root.COLUMN_DOCUMENT_ID, "root",
                Root.COLUMN_TITLE, "Files without trees", Root.COLUMN_FLAGS, 0));
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        if (!documentId.equals("root") && !documentId.equals("file")) {
            throw new FileNotFoundException(documentId);
        }
        return row(projection, Map.of(
                Document.COLUMN_DOCUMENT_ID, documentId,
                Document.COLUMN_DISPLAY_NAME, documentId.equals("root") ? "Files" : "legacy.txt",
                Document.COLUMN_MIME_TYPE, documentId.equals("root") ? Document.MIME_TYPE_DIR : "text/plain",
                Document.COLUMN_FLAGS, 0, Document.COLUMN_SIZE, 6L,
                Document.COLUMN_LAST_MODIFIED, 0L));
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        if (!parentDocumentId.equals("root")) throw new FileNotFoundException(parentDocumentId);
        return queryDocument("file", projection);
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (!documentId.equals("file") || !mode.equals("r")) throw new FileNotFoundException(documentId);
        if (signal != null) signal.throwIfCanceled();
        File file = new File(getContext().getCacheDir(), "file-only-provider.txt");
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write("legacy".getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw (FileNotFoundException) new FileNotFoundException(e.getMessage()).initCause(e);
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private Cursor row(String[] projection, Map<String, Object> values) {
        String[] columns = projection != null ? projection : values.keySet().toArray(new String[0]);
        MatrixCursor cursor = new MatrixCursor(columns);
        MatrixCursor.RowBuilder builder = cursor.newRow();
        for (String column : columns) builder.add(values.get(column));
        return cursor;
    }
}
