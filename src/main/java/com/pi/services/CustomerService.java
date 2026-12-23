package com.pi.services;

import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.util.List;

/** Customers and their insured properties. */
public final class CustomerService {

    private final Ctx ctx;

    public CustomerService(Ctx ctx) {
        this.ctx = ctx;
    }

    public long createCustomer(String token, String fullName, String email, String phone) {
        final Principal p = ctx.require(token, Perm.CUSTOMER_WRITE);
        try {
            final String name = Shared.required(fullName, "Full name", 120);
            final String mail = Shared.optional(email, "Email", 120);
            final String tel = Shared.optional(phone, "Phone", 30);
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    checkDuplicate(d, -1L, name, mail);
                    long id = d.insert("INSERT INTO customer (customer_no, full_name, email, phone, status, created_by, created_at) "
                            + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)", tempRef("TMP-"), name, mail, tel,
                            p.getUsername(), ctx.clock.now());
                    d.update("UPDATE customer SET customer_no = ? WHERE id = ?",
                            "CUS-" + String.format("%06d", Long.valueOf(id)), Long.valueOf(id));
                    ctx.audit.record(p, "CREATE_CUSTOMER", "customer", Long.valueOf(id), "SUCCESS", "customer created");
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CREATE_CUSTOMER", "customer", null, e);
            throw e;
        }
    }

    public void updateCustomer(String token, final long id, String fullName, String email, String phone, String status) {
        final Principal p = ctx.require(token, Perm.CUSTOMER_WRITE);
        try {
            final String name = Shared.required(fullName, "Full name", 120);
            final String mail = Shared.optional(email, "Email", 120);
            final String tel = Shared.optional(phone, "Phone", 30);
            final String st = status == null ? "" : status.trim();
            if (!"ACTIVE".equals(st) && !"INACTIVE".equals(st)) {
                throw PiException.validation("Status must be ACTIVE or INACTIVE");
            }
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    if (d.queryOne("SELECT id FROM customer WHERE id = ?", Long.valueOf(id)) == null) {
                        throw PiException.notFound("Customer not found");
                    }
                    checkDuplicate(d, id, name, mail);
                    d.update("UPDATE customer SET full_name = ?, email = ?, phone = ?, status = ? WHERE id = ?",
                            name, mail, tel, st, Long.valueOf(id));
                    ctx.audit.record(p, "UPDATE_CUSTOMER", "customer", Long.valueOf(id), "SUCCESS", "status " + st);
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "UPDATE_CUSTOMER", "customer", Long.valueOf(id), e);
            throw e;
        }
    }

    public List<Row> searchCustomers(String token, String text) {
        ctx.require(token, Perm.CUSTOMER_READ);
        String t = text == null ? "" : text.trim();
        if (t.length() < 2) {
            throw PiException.validation("Enter at least 2 characters to search");
        }
        String like = "%" + escapeLike(t.toLowerCase()) + "%";
        return ctx.db.query("SELECT id, customer_no, full_name, email, phone, status FROM customer "
                + "WHERE LOWER(full_name) LIKE ? ESCAPE '\\' OR LOWER(COALESCE(email, '')) LIKE ? ESCAPE '\\' "
                + "OR LOWER(customer_no) LIKE ? ESCAPE '\\' ORDER BY full_name, id FETCH FIRST "
                + ctx.config.searchLimit() + " ROWS ONLY", like, like, like);
    }

    public Row getCustomer(String token, long id) {
        ctx.require(token, Perm.CUSTOMER_READ);
        Row r = ctx.db.queryOne("SELECT id, customer_no, full_name, email, phone, status, created_by, created_at "
                + "FROM customer WHERE id = ?", Long.valueOf(id));
        if (r == null) {
            throw PiException.notFound("Customer not found");
        }
        return r;
    }

    public long addProperty(String token, final long customerId, String addressLine, String postcode,
                            String territoryCode, String constructionCode, final int yearBuilt,
                            final long replacementCostCents, final boolean floodZone) {
        final Principal p = ctx.require(token, Perm.CUSTOMER_WRITE);
        try {
            final String addr = Shared.required(addressLine, "Address", 160);
            final String pc = Shared.required(postcode, "Postcode", 12);
            final String terr = Shared.required(territoryCode, "Territory", 8).toUpperCase();
            final String cons = Shared.required(constructionCode, "Construction", 12).toUpperCase();
            if (yearBuilt < 1800 || yearBuilt > 2100) {
                throw PiException.validation("Year built must be between 1800 and 2100");
            }
            if (replacementCostCents <= 0 || replacementCostCents > Money.MAX_CENTS) {
                throw PiException.validation("Replacement cost must be greater than zero and within the allowed maximum");
            }
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    if (d.queryOne("SELECT id FROM customer WHERE id = ?", Long.valueOf(customerId)) == null) {
                        throw PiException.notFound("Customer not found");
                    }
                    if (d.queryOne("SELECT base_rate_bp FROM rating_factor WHERE territory_code = ? AND construction_code = ?",
                            terr, cons) == null) {
                        throw PiException.validation("Unknown territory or construction code combination");
                    }
                    long id = d.insert("INSERT INTO property (customer_id, address_line, postcode, territory_code, construction_code, "
                            + "year_built, replacement_cost_cents, flood_zone, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            Long.valueOf(customerId), addr, pc, terr, cons, Integer.valueOf(yearBuilt),
                            Long.valueOf(replacementCostCents), floodZone ? "Y" : "N", ctx.clock.now());
                    ctx.audit.record(p, "ADD_PROPERTY", "property", Long.valueOf(id), "SUCCESS",
                            "customer " + customerId + " " + terr + "/" + cons);
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "ADD_PROPERTY", "property", null, e);
            throw e;
        }
    }

    public List<Row> listProperties(String token, long customerId) {
        ctx.require(token, Perm.CUSTOMER_READ);
        return ctx.db.query("SELECT id, customer_id, address_line, postcode, territory_code, construction_code, year_built, "
                + "replacement_cost_cents, flood_zone FROM property WHERE customer_id = ? ORDER BY id FETCH FIRST "
                + ctx.config.searchLimit() + " ROWS ONLY", Long.valueOf(customerId));
    }

    public List<Row> customerHistory(String token, long customerId) {
        ctx.require(token, Perm.CUSTOMER_READ);
        return ctx.db.query("SELECT po.id, po.policy_no, po.status, po.coverage_limit_cents, po.annual_premium_cents, "
                + "po.effective_date, po.expiry_date, pr.address_line FROM policy po JOIN property pr ON pr.id = po.property_id "
                + "WHERE po.customer_id = ? ORDER BY po.id FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY",
                Long.valueOf(customerId));
    }

    // ------------------------------------------------------------------ helpers

    /** Rejects another customer (id differs from selfId) with the same email or the same full name, ignoring case. */
    private static void checkDuplicate(Database d, long selfId, String name, String email) {
        if (email != null && d.queryLong("SELECT COUNT(*) FROM customer WHERE LOWER(email) = ? AND id <> ?",
                email.toLowerCase(), Long.valueOf(selfId)) > 0) {
            throw PiException.conflict("Another customer already has this email address");
        }
        if (d.queryLong("SELECT COUNT(*) FROM customer WHERE LOWER(full_name) = ? AND id <> ?",
                name.toLowerCase(), Long.valueOf(selfId)) > 0) {
            throw PiException.conflict("Another customer already has this name");
        }
    }

    private static String tempRef(String prefix) {
        return prefix + Long.toString(Math.abs(System.nanoTime() % 1000000000000L));
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
