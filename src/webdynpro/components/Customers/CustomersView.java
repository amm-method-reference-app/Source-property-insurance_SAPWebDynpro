package com.pi.wd.customers;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateCustomersView, wdGetCustomersController and the IWDCustomEvent action signature: UNVERIFIED WD4J API:
 * confirm in NWDS.
 *
 * Customers: search, create, edit, property list and add, customer history. Each handler reads inputs from context,
 * calls AppGateway, puts results back into context nodes and reports messages. No authorization is decided here;
 * the back end checks CUSTOMER_READ and CUSTOMER_WRITE on every call.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.pi.web.WdAdapter;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class CustomersView {

    private static final String SEARCH = "Search";
    private static final String LIST = "Customers";
    private static final String EDIT = "EditCustomer";
    private static final String NEW = "NewCustomer";
    private static final String PROPS = "Properties";
    private static final String NEW_PROP = "NewProperty";
    private static final String HISTORY = "History";

    private static final String[] CUSTOMER_COLS = {"id", "customer_no", "full_name", "email", "phone", "status"};
    private static final String[] PROPERTY_COLS = {"id", "address_line", "postcode", "territory_code",
            "construction_code", "year_built", "replacement_cost_cents", "flood_zone"};
    private static final String[] HISTORY_COLS = {"id", "policy_no", "status", "coverage_limit_cents",
            "annual_premium_cents", "effective_date", "expiry_date", "address_line"};
    private static final String[] NEW_CUSTOMER_FIELDS = {"FullName", "Email", "Phone"};
    private static final String[] NEW_PROPERTY_FIELDS = {"AddressLine", "Postcode", "Territory", "Construction",
            "YearBuilt", "ReplacementCost"};

    private final IPrivateCustomersView wdThis;
    private ViewSupport ui;

    public CustomersView(IPrivateCustomersView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetCustomersController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    /** Search box: Search.Text. Matches name, email and customer number (back end, CUSTOMER_READ). */
    public void onActionSearch(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                refreshList(s);
            }
        });
    }

    /** Loads the lead-selected customer into EditCustomer, then its properties and policy history. */
    public void onActionSelect(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(LIST, "id", "customer");
                Row c = ui.gw().getCustomer(s, id);
                ui.put(EDIT, "Id", String.valueOf(id));
                ui.put(EDIT, "FullName", c.str("full_name"));
                ui.put(EDIT, "Email", c.str("email"));
                ui.put(EDIT, "Phone", c.str("phone"));
                ui.put(EDIT, "Status", c.str("status"));
                loadPropertiesAndHistory(s, id);
            }
        });
    }

    public void onActionCreate(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.gw().createCustomer(s, ui.text(NEW, "FullName"), ui.text(NEW, "Email"), ui.text(NEW, "Phone"));
                ui.clearInputs(NEW, NEW_CUSTOMER_FIELDS);
                ui.info("Customer created with id " + id);
            }
        });
    }

    public void onActionSave(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.id(EDIT, "Id", "Customer");
                ui.gw().updateCustomer(s, id, ui.text(EDIT, "FullName"), ui.text(EDIT, "Email"),
                        ui.text(EDIT, "Phone"), ui.text(EDIT, "Status"));
                refreshList(s);
                ui.info("Customer saved");
            }
        });
    }

    public void onActionAddProperty(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long customerId = ui.id(EDIT, "Id", "Customer");
                long propertyId = ui.gw().addProperty(s, customerId, ui.text(NEW_PROP, "AddressLine"),
                        ui.text(NEW_PROP, "Postcode"), ui.text(NEW_PROP, "Territory"), ui.text(NEW_PROP, "Construction"),
                        ui.text(NEW_PROP, "YearBuilt"), ui.text(NEW_PROP, "ReplacementCost"),
                        WdAdapter.getFlag(ui.root(), NEW_PROP, "FloodZone"));
                ui.clearInputs(NEW_PROP, NEW_PROPERTY_FIELDS);
                loadPropertiesAndHistory(s, customerId);
                ui.info("Property added with id " + propertyId);
            }
        });
    }

    /** Refreshes the property list and the policy history of the customer in EditCustomer.Id. */
    public void onActionLoadHistory(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                loadPropertiesAndHistory(s, ui.id(EDIT, "Id", "Customer"));
            }
        });
    }

    private void refreshList(AppGateway.UiSession s) {
        List<Row> rows = ui.gw().searchCustomers(s, ui.text(SEARCH, "Text"));
        ui.rows(LIST, rows, CUSTOMER_COLS);
        ui.info(rows.size() + " customer(s) found");
    }

    private void loadPropertiesAndHistory(AppGateway.UiSession s, long customerId) {
        ui.rows(PROPS, ui.gw().listProperties(s, customerId), PROPERTY_COLS);
        ui.rows(HISTORY, ui.gw().customerHistory(s, customerId), HISTORY_COLS);
    }
}
