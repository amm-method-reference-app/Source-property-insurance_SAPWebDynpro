package com.pi.wd.documents;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateDocumentsView, wdGetDocumentsController, the IWDCustomEvent signature and the FileUpload / FileDownload
 * UI element data binding: UNVERIFIED WD4J API: confirm in NWDS.
 *
 * Documents: upload (2,000,000 byte limit, content-type choice), list, download, correspondence generation and list.
 * The back end checks DOCUMENT_READ and DOCUMENT_WRITE, the content type (PDF, text, PNG), the file signature and the
 * configured size maximum on every upload. The size check here is only a friendly early message.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.pi.web.WdAdapter;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class DocumentsView {

    private static final String UPLOAD = "Upload";
    private static final String OWNER = "Owner";
    private static final String DOCS = "Documents";
    private static final String DOWNLOAD = "Download";
    private static final String CORR = "Correspondence";
    private static final String CORR_LIST = "CorrespondenceList";

    private static final String[] DOC_COLS = {"id", "owner_type", "owner_id", "file_name", "content_type", "size_bytes",
            "sha256", "uploaded_by", "created_at"};
    private static final String[] CORR_COLS = {"id", "template_code", "subject", "rendered_body", "created_by", "created_at"};

    private final IPrivateDocumentsView wdThis;
    private ViewSupport ui;

    public DocumentsView(IPrivateDocumentsView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetDocumentsController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    /**
     * Uploads the file held in Upload.Data (binary attribute filled by the FileUpload element). Owner type is a
     * dropdown value CUSTOMER, POLICY or CLAIM; ContentType is application/pdf, text/plain or image/png.
     */
    public void onActionUpload(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                byte[] data = WdAdapter.getBytes(ui.root(), UPLOAD, "Data");
                long docId = ui.gw().uploadDocument(s, ui.text(UPLOAD, "OwnerType"), ui.id(UPLOAD, "OwnerId", "Owner id"),
                        ui.text(UPLOAD, "FileName"), ui.text(UPLOAD, "ContentType"), data);
                WdAdapter.setBytes(ui.root(), UPLOAD, "Data", null);
                ui.put(UPLOAD, "FileName", "");
                ui.info("Document " + docId + " stored");
            }
        });
    }

    /** Lists documents of the owner in Owner.Type and Owner.Id. */
    public void onActionList(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> rows = ui.gw().documentsForOwner(s, ui.text(OWNER, "Type"), ui.id(OWNER, "Id", "Owner id"));
                ui.rows(DOCS, rows, DOC_COLS);
                ui.info(rows.size() + " document(s)");
            }
        });
    }

    /**
     * Puts the bytes of the selected document into Download.Data and its name into Download.FileName. A FileDownload
     * element bound to those attributes offers the file to the browser. The back end audits each download.
     */
    public void onActionDownload(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long docId = ui.selectedId(DOCS, "id", "document");
                byte[] data = ui.gw().downloadDocument(s, docId);
                WdAdapter.setBytes(ui.root(), DOWNLOAD, "Data", data);
                ui.put(DOWNLOAD, "FileName", ui.selectedText(DOCS, "file_name"));
                ui.put(DOWNLOAD, "ContentType", ui.selectedText(DOCS, "content_type"));
                ui.info("Document ready for download");
            }
        });
    }

    /** Renders a template for the policy in Correspondence.PolicyId and stores it. */
    public void onActionGenerate(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long policyId = ui.id(CORR, "PolicyId", "Policy");
                long id = ui.gw().generateCorrespondence(s, ui.text(CORR, "TemplateCode"), policyId);
                ui.rows(CORR_LIST, ui.gw().correspondenceForPolicy(s, policyId), CORR_COLS);
                ui.info("Correspondence " + id + " generated");
            }
        });
    }

    public void onActionListCorrespondence(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long policyId = ui.id(CORR, "PolicyId", "Policy");
                ui.rows(CORR_LIST, ui.gw().correspondenceForPolicy(s, policyId), CORR_COLS);
            }
        });
    }
}
