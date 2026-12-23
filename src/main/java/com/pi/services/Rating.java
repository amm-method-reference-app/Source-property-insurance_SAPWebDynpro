package com.pi.services;

import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;

/**
 * Premium rating: base rate from rating_factor, flood surcharge from configuration, and the minimum premium.
 * Pure calculation on top of a database read; it writes nothing and is safe to call inside any transaction.
 */
public final class Rating {

    private Rating() {
    }

    /** Priced breakdown of one coverage. All amounts are integer cents. */
    public static final class Quote {
        public final long limitCents;
        public final long baseRateBp;
        public final long basePremiumCents;
        public final long floodSurchargeCents;
        public final long premiumCents;
        public final boolean minimumApplied;

        public Quote(long limitCents, long baseRateBp, long basePremiumCents, long floodSurchargeCents,
                     long premiumCents, boolean minimumApplied) {
            this.limitCents = limitCents;
            this.baseRateBp = baseRateBp;
            this.basePremiumCents = basePremiumCents;
            this.floodSurchargeCents = floodSurchargeCents;
            this.premiumCents = premiumCents;
            this.minimumApplied = minimumApplied;
        }
    }

    /**
     * base = limit x base_rate_bp (half up); surcharge = base x flood_zone.surcharge_bp when flood zone;
     * premium = base + surcharge, raised to policy.min_premium_cents when lower.
     */
    public static Quote price(Database db, ConfigService cfg, long limitCents, String territoryCode,
                              String constructionCode, boolean floodZone) {
        if (limitCents <= 0 || limitCents > Money.MAX_CENTS) {
            throw PiException.validation("Coverage limit must be greater than zero");
        }
        Row rf = db.queryOne("SELECT base_rate_bp FROM rating_factor WHERE territory_code = ? AND construction_code = ?",
                territoryCode, constructionCode);
        if (rf == null) {
            throw PiException.validation("No rating factor for territory " + territoryCode
                    + " and construction " + constructionCode);
        }
        long rateBp = rf.lng("base_rate_bp");
        long base = Money.mulBp(limitCents, rateBp);
        long surcharge = floodZone ? Money.mulBp(base, cfg.getLong("flood_zone.surcharge_bp")) : 0L;
        long premium = Money.add(base, surcharge);
        long minimum = cfg.getLong("policy.min_premium_cents");
        boolean minimumApplied = false;
        if (premium < minimum) {
            premium = minimum;
            minimumApplied = true;
        }
        return new Quote(limitCents, rateBp, base, surcharge, premium, minimumApplied);
    }
}
