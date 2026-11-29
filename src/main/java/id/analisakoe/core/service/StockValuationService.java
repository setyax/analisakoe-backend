package id.analisakoe.core.service;

import id.analisakoe.context.ContextService;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Service("stockValuationService")
public class StockValuationService {

    @PersistenceContext
    private EntityManager em;

    @Autowired
    private ContextService context;

    private Long tenant() { return context.tenantId(); }

    /** Satu baris dokumen yang perlu dikonversi ke satuan dasar item. */
    public static final class ConversionLine {
        public final Long itemId;
        public final Long uomId;
        public final BigDecimal qty;
        public final BigDecimal unitCost;

        public ConversionLine(Long itemId, Long uomId, BigDecimal qty, BigDecimal unitCost) {
            this.itemId = itemId;
            this.uomId = uomId;
            this.qty = qty;
            this.unitCost = unitCost;
        }
    }

    private static final class ConversionPair {
        private final Long from;
        private final Long to;

        private ConversionPair(Long from, Long to) {
            this.from = from;
            this.to = to;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof ConversionPair)) return false;
            ConversionPair other = (ConversionPair) obj;
            return java.util.Objects.equals(from, other.from) && java.util.Objects.equals(to, other.to);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(from, to);
        }
    }

    /**
     * Konversi qty & unit cost dari satuan dokumen (uomId) ke satuan dasar item.
     * Return: [0] = qty dalam satuan dasar, [1] = unit cost per satuan dasar.
     * Nilai total tetap konsisten: qtyBase * costBase == qtyLine * costLine.
     */
    public BigDecimal[] convertLineToBase(Long itemId, Long uomId, BigDecimal qty, BigDecimal unitCost) {
        return convertLinesToBase(List.of(new ConversionLine(itemId, uomId, qty, unitCost))).get(0);
    }

    /**
     * Versi batch: semua metadata item, faktor konversi, dan UoM set diambil
     * dalam maksimal tiga query native, bukan satu query per baris.
     * Urutan hasil selalu mengikuti urutan input.
     */
    public List<BigDecimal[]> convertLinesToBase(List<ConversionLine> lines) {
        List<BigDecimal[]> results = new ArrayList<>();
        if (lines == null || lines.isEmpty()) return results;

        Set<Long> itemIds = new LinkedHashSet<>();
        Set<Long> uomIds = new LinkedHashSet<>();

        for (ConversionLine line : lines) {
            BigDecimal q = line.qty == null ? BigDecimal.ZERO : line.qty;
            BigDecimal c = line.unitCost == null ? BigDecimal.ZERO : line.unitCost;
            results.add(new BigDecimal[]{ q, c });
            if (line.uomId == null || line.itemId == null) continue;
            itemIds.add(line.itemId);
            uomIds.add(line.uomId);
        }

        Map<Long, Long> baseUomById = new HashMap<>();
        Map<Long, Long> itemSetById = new HashMap<>();
        if (!itemIds.isEmpty()) {
            List<?> rows = em.createNativeQuery(
                "SELECT id, base_uom_id, uom_set_id FROM md.item " +
                "WHERE tenant_id = :tenant AND id IN (:ids)")
                .setParameter("tenant", tenant())
                .setParameter("ids", new ArrayList<>(itemIds))
                .getResultList();
            for (Object rowObj : rows) {
                Object[] row = (Object[]) rowObj;
                Long id = longValue(row[0]);
                if (id == null) continue;
                baseUomById.put(id, longValue(row[1]));
                itemSetById.put(id, longValue(row[2]));
            }
        }

        Set<ConversionPair> pairs = new LinkedHashSet<>();
        for (ConversionLine line : lines) {
            if (line.uomId == null || line.itemId == null) continue;
            Long baseUom = baseUomById.get(line.itemId);
            if (baseUom == null || baseUom.equals(line.uomId)) continue;
            pairs.add(new ConversionPair(line.uomId, baseUom));
            pairs.add(new ConversionPair(baseUom, line.uomId));
            uomIds.add(baseUom);
        }

        Map<ConversionPair, BigDecimal> factors = new HashMap<>();
        Map<Long, Map<Long, BigDecimal>> setFactors = new HashMap<>();
        if (!pairs.isEmpty() && !uomIds.isEmpty()) {
            List<Long> uomParams = new ArrayList<>(uomIds);

            List<?> factorRows = em.createNativeQuery(
                "SELECT from_uom_id, to_uom_id, factor FROM md.uom_conversion " +
                "WHERE tenant_id = :tenant AND from_uom_id IN (:uoms) AND to_uom_id IN (:uoms)")
                .setParameter("tenant", tenant())
                .setParameter("uoms", uomParams)
                .getResultList();
            for (Object rowObj : factorRows) {
                Object[] row = (Object[]) rowObj;
                ConversionPair pair = new ConversionPair(longValue(row[0]), longValue(row[1]));
                if (pairs.contains(pair) && row[2] != null) {
                    factors.put(pair, new BigDecimal(row[2].toString()));
                }
            }

            List<?> setRows = em.createNativeQuery(
                "SELECT usd.uom_set_id, usd.uom_id, usd.conversion_factor " +
                "FROM md.uom_set_dtl usd " +
                "JOIN md.uom_set us ON us.id = usd.uom_set_id " +
                "WHERE us.tenant_id = :tenant AND usd.uom_id IN (:uoms)")
                .setParameter("tenant", tenant())
                .setParameter("uoms", uomParams)
                .getResultList();
            for (Object rowObj : setRows) {
                Object[] row = (Object[]) rowObj;
                Long setId = longValue(row[0]);
                Long uomId = longValue(row[1]);
                if (setId == null || uomId == null || row[2] == null) continue;
                setFactors.computeIfAbsent(setId, k -> new HashMap<>())
                    .put(uomId, new BigDecimal(row[2].toString()));
            }
        }

        for (int i = 0; i < lines.size(); i++) {
            ConversionLine line = lines.get(i);
            if (line.uomId == null || line.itemId == null) continue;
            Long baseUom = baseUomById.get(line.itemId);
            if (baseUom == null || baseUom.equals(line.uomId)) continue;

            BigDecimal lineF = null;
            BigDecimal baseF = null;

            // 1) Konversi langsung di md.uom_conversion
            BigDecimal direct = factors.get(new ConversionPair(line.uomId, baseUom));
            if (direct != null) {
                lineF = BigDecimal.ONE;
                baseF = BigDecimal.ONE.divide(direct, 8, RoundingMode.HALF_UP);
            } else {
                BigDecimal reverse = factors.get(new ConversionPair(baseUom, line.uomId));
                if (reverse != null && reverse.compareTo(BigDecimal.ZERO) > 0) {
                    lineF = reverse;
                    baseF = BigDecimal.ONE;
                }
            }

            // 2) UoM Set: pakai set milik item kalau ada; kalau tidak, cari set yang memuat kedua satuan
            if (lineF == null) {
                Map<Long, BigDecimal> chosen = null;
                Map<Long, BigDecimal> ownSet = setFactors.get(itemSetById.get(line.itemId));
                if (ownSet != null && ownSet.containsKey(line.uomId) && ownSet.containsKey(baseUom)) {
                    chosen = ownSet;
                }
                if (chosen == null) {
                    for (Long setId : new TreeSet<>(setFactors.keySet())) {
                        Map<Long, BigDecimal> candidate = setFactors.get(setId);
                        if (candidate.containsKey(line.uomId) && candidate.containsKey(baseUom)) {
                            chosen = candidate;
                            break;
                        }
                    }
                }
                if (chosen != null) {
                    lineF = chosen.get(line.uomId);
                    baseF = chosen.get(baseUom);
                }
            }

            if (lineF == null || baseF == null
                    || lineF.compareTo(BigDecimal.ZERO) == 0 || baseF.compareTo(BigDecimal.ZERO) == 0) {
                continue;
            }

            // 1 lineUom = lineF satuan-set; 1 baseUom = baseF satuan-set
            // qtyBase = qty * lineF / baseF; costBase = cost * lineF / baseF
            BigDecimal ratio = lineF.divide(baseF, 8, RoundingMode.HALF_UP);
            BigDecimal[] current = results.get(i);
            results.set(i, new BigDecimal[]{
                current[0].multiply(ratio).setScale(4, RoundingMode.HALF_UP),
                current[1].multiply(ratio)
            });
        }

        return results;
    }

    private static Long longValue(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    @Transactional
    public void stockIn(Long itemId, Long warehouseId, BigDecimal qty, BigDecimal unitCost,
                        LocalDate date, String refType, Long refId, String refNo, String remarks) {
        if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) return;
        if (warehouseId == null) warehouseId = 1L;

        Object[] current = getOrCreateBalance(itemId, warehouseId);
        BigDecimal oldQty   = new BigDecimal(current[0].toString());
        BigDecimal oldValue = new BigDecimal(current[2].toString());

        BigDecimal newQty     = oldQty.add(qty);
        BigDecimal addValue   = qty.multiply(unitCost);
        BigDecimal newValue   = oldValue.add(addValue);
        BigDecimal newAvgCost = newQty.compareTo(BigDecimal.ZERO) > 0
            ? newValue.divide(newQty, 4, RoundingMode.HALF_UP)
            : BigDecimal.ZERO;

        em.createNativeQuery(
            "UPDATE inv.stock_balance SET qty = :qty, avg_cost = :avg, total_value = :val, last_updated = NOW() " +
            "WHERE tenant_id = :tenant AND item_id = :itemId AND warehouse_id = :whId")
            .setParameter("tenant", tenant()).setParameter("qty", newQty).setParameter("avg", newAvgCost)
            .setParameter("val", newValue).setParameter("itemId", itemId)
            .setParameter("whId", warehouseId).executeUpdate();

        insertMovement(date, itemId, warehouseId, "IN", qty, unitCost, addValue,
                       newQty, newAvgCost, refType, refId, refNo, remarks);
    }

    @Transactional
    public BigDecimal stockOut(Long itemId, Long warehouseId, BigDecimal qty,
                                LocalDate date, String refType, Long refId, String refNo, String remarks) {
        if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) return BigDecimal.ZERO;
        if (warehouseId == null) warehouseId = 1L;

        Object[] current = getOrCreateBalance(itemId, warehouseId);
        BigDecimal oldQty   = new BigDecimal(current[0].toString());
        BigDecimal avgCost  = new BigDecimal(current[1].toString());
        BigDecimal oldValue = new BigDecimal(current[2].toString());

        if (oldQty.compareTo(qty) < 0) {
            throw new RuntimeException("Stok tidak cukup untuk item ID " + itemId +
                ". Tersedia: " + oldQty + ", dibutuhkan: " + qty);
        }

        BigDecimal newQty     = oldQty.subtract(qty);
        BigDecimal cogs       = qty.multiply(avgCost);
        BigDecimal newValue   = oldValue.subtract(cogs);
        BigDecimal newAvgCost = newQty.compareTo(BigDecimal.ZERO) > 0
            ? newValue.divide(newQty, 4, RoundingMode.HALF_UP)
            : avgCost;

        em.createNativeQuery(
            "UPDATE inv.stock_balance SET qty = :qty, avg_cost = :avg, total_value = :val, last_updated = NOW() " +
            "WHERE tenant_id = :tenant AND item_id = :itemId AND warehouse_id = :whId")
            .setParameter("tenant", tenant()).setParameter("qty", newQty).setParameter("avg", newAvgCost)
            .setParameter("val", newValue).setParameter("itemId", itemId)
            .setParameter("whId", warehouseId).executeUpdate();

        insertMovement(date, itemId, warehouseId, "OUT", qty, avgCost, cogs,
                       newQty, newAvgCost, refType, refId, refNo, remarks);

        return avgCost;
    }

    /** Tenant-aware stock IN used by audited source-document reversals. */
    @Transactional
    public void stockInForTenant(Long tenantId, Long itemId, Long warehouseId, BigDecimal qty,
                                 BigDecimal unitCost, LocalDate date, String refType,
                                 Long refId, String refNo, String remarks) {
        if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Qty stock IN harus lebih besar dari nol.");
        }
        if (unitCost == null || unitCost.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Unit cost stock IN tidak valid.");
        }
        Object[] current = getOrCreateBalanceForTenant(tenantId, itemId, warehouseId);
        BigDecimal oldQty = new BigDecimal(current[0].toString());
        BigDecimal oldValue = new BigDecimal(current[2].toString());
        BigDecimal newQty = oldQty.add(qty);
        BigDecimal addValue = qty.multiply(unitCost);
        BigDecimal newValue = oldValue.add(addValue);
        BigDecimal newAvgCost = newQty.compareTo(BigDecimal.ZERO) > 0
                ? newValue.divide(newQty, 4, RoundingMode.HALF_UP) : BigDecimal.ZERO;

        em.createNativeQuery(
                "UPDATE inv.stock_balance SET qty=:qty, avg_cost=:avg, total_value=:val, last_updated=NOW() " +
                "WHERE tenant_id=:tenantId AND item_id=:itemId AND warehouse_id=:whId")
                .setParameter("qty", newQty).setParameter("avg", newAvgCost).setParameter("val", newValue)
                .setParameter("tenantId", tenantId).setParameter("itemId", itemId).setParameter("whId", warehouseId)
                .executeUpdate();
        insertMovementForTenant(tenantId, date, itemId, warehouseId, "IN", qty, unitCost, addValue,
                newQty, newAvgCost, refType, refId, refNo, remarks);
    }

    /** Tenant-aware stock OUT used by Delivery Order Goods Issue. */
    @Transactional
    public BigDecimal stockOutForTenant(Long tenantId, Long itemId, Long warehouseId, BigDecimal qty,
                                        LocalDate date, String refType, Long refId,
                                        String refNo, String remarks) {
        if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Qty stock OUT harus lebih besar dari nol.");
        }
        Object[] current = getOrCreateBalanceForTenant(tenantId, itemId, warehouseId);
        BigDecimal oldQty = new BigDecimal(current[0].toString());
        BigDecimal avgCost = new BigDecimal(current[1].toString());
        BigDecimal oldValue = new BigDecimal(current[2].toString());
        if (oldQty.compareTo(qty) < 0) {
            throw new IllegalStateException("Stok tidak cukup untuk item ID " + itemId +
                    ". Tersedia: " + oldQty + ", dibutuhkan: " + qty);
        }
        BigDecimal newQty = oldQty.subtract(qty);
        BigDecimal cogs = qty.multiply(avgCost);
        BigDecimal newValue = oldValue.subtract(cogs);
        BigDecimal newAvgCost = newQty.compareTo(BigDecimal.ZERO) > 0
                ? newValue.divide(newQty, 4, RoundingMode.HALF_UP) : avgCost;

        em.createNativeQuery(
                "UPDATE inv.stock_balance SET qty=:qty, avg_cost=:avg, total_value=:val, last_updated=NOW() " +
                "WHERE tenant_id=:tenantId AND item_id=:itemId AND warehouse_id=:whId")
                .setParameter("qty", newQty).setParameter("avg", newAvgCost).setParameter("val", newValue)
                .setParameter("tenantId", tenantId).setParameter("itemId", itemId).setParameter("whId", warehouseId)
                .executeUpdate();
        insertMovementForTenant(tenantId, date, itemId, warehouseId, "OUT", qty, avgCost, cogs,
                newQty, newAvgCost, refType, refId, refNo, remarks);
        return avgCost;
    }

    private Object[] getOrCreateBalanceForTenant(Long tenantId, Long itemId, Long warehouseId) {
        @SuppressWarnings("unchecked")
        List<?> rows = em.createNativeQuery(
                "SELECT qty, avg_cost, total_value FROM inv.stock_balance " +
                "WHERE tenant_id=:tenantId AND item_id=:itemId AND warehouse_id=:whId FOR UPDATE")
                .setParameter("tenantId", tenantId).setParameter("itemId", itemId).setParameter("whId", warehouseId)
                .getResultList();
        if (rows.isEmpty()) {
            em.createNativeQuery(
                    "INSERT INTO inv.stock_balance (tenant_id,item_id,warehouse_id,qty,avg_cost,total_value) " +
                    "VALUES (:tenantId,:itemId,:whId,0,0,0) ON CONFLICT (tenant_id,item_id,warehouse_id) DO NOTHING")
                    .setParameter("tenantId", tenantId).setParameter("itemId", itemId).setParameter("whId", warehouseId)
                    .executeUpdate();
            rows = em.createNativeQuery(
                    "SELECT qty, avg_cost, total_value FROM inv.stock_balance " +
                    "WHERE tenant_id=:tenantId AND item_id=:itemId AND warehouse_id=:whId")
                    .setParameter("tenantId", tenantId).setParameter("itemId", itemId).setParameter("whId", warehouseId)
                    .getResultList();
        }
        if (rows.isEmpty()) throw new IllegalStateException("Gagal membuat saldo stok untuk item " + itemId + ".");
        Object[] row = (Object[]) rows.get(0);
        return new Object[] {
                row[0] != null ? row[0] : BigDecimal.ZERO,
                row[1] != null ? row[1] : BigDecimal.ZERO,
                row[2] != null ? row[2] : BigDecimal.ZERO
        };
    }

    private void insertMovementForTenant(Long tenantId, LocalDate date, Long itemId, Long warehouseId,
                                         String direction, BigDecimal qty, BigDecimal unitCost,
                                         BigDecimal totalCost, BigDecimal balanceQty, BigDecimal balanceAvgCost,
                                         String refType, Long refId, String refNo, String remarks) {
        em.createNativeQuery(
                "INSERT INTO inv.stock_movement (tenant_id,movement_date,item_id,warehouse_id,direction, " +
                "qty,unit_cost,total_cost,balance_qty,balance_avg_cost,reference_type,reference_id,reference_no,remarks) " +
                "VALUES (:tenantId,:dt,:itemId,:whId,:dir,:qty,:uc,:tc,:bq,:bac,:rt,:rid,:rno,:rem)")
                .setParameter("tenantId", tenantId).setParameter("dt", date).setParameter("itemId", itemId)
                .setParameter("whId", warehouseId).setParameter("dir", direction).setParameter("qty", qty)
                .setParameter("uc", unitCost).setParameter("tc", totalCost).setParameter("bq", balanceQty)
                .setParameter("bac", balanceAvgCost).setParameter("rt", refType).setParameter("rid", refId)
                .setParameter("rno", refNo).setParameter("rem", remarks).executeUpdate();
    }

    private Object[] getOrCreateBalance(Long itemId, Long warehouseId) {
        List<?> rows = em.createNativeQuery(
            "SELECT qty, avg_cost, total_value FROM inv.stock_balance " +
            "WHERE tenant_id = :tenant AND item_id = :itemId AND warehouse_id = :whId FOR UPDATE")
            .setParameter("tenant", tenant()).setParameter("itemId", itemId)
            .setParameter("whId", warehouseId).getResultList();

        if (rows.isEmpty()) {
            em.createNativeQuery(
                "INSERT INTO inv.stock_balance (tenant_id, item_id, warehouse_id, qty, avg_cost, total_value) " +
                "VALUES (:tenant, :itemId, :whId, 0, 0, 0) ON CONFLICT DO NOTHING")
                .setParameter("tenant", tenant()).setParameter("itemId", itemId)
                .setParameter("whId", warehouseId).executeUpdate();
            return new Object[] { BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO };
        }
        Object[] row = (Object[]) rows.get(0);
        return new Object[] {
            row[0] != null ? row[0] : BigDecimal.ZERO,
            row[1] != null ? row[1] : BigDecimal.ZERO,
            row[2] != null ? row[2] : BigDecimal.ZERO
        };
    }

    private void insertMovement(LocalDate date, Long itemId, Long warehouseId, String direction,
                                 BigDecimal qty, BigDecimal unitCost, BigDecimal totalCost,
                                 BigDecimal balQty, BigDecimal balAvgCost,
                                 String refType, Long refId, String refNo, String remarks) {
        em.createNativeQuery(
            "INSERT INTO inv.stock_movement (tenant_id, movement_date, item_id, warehouse_id, direction, " +
            "qty, unit_cost, total_cost, balance_qty, balance_avg_cost, reference_type, reference_id, reference_no, remarks) " +
            "VALUES (:tenant, :dt, :itemId, :whId, :dir, :qty, :uc, :tc, :bq, :bac, :rt, :rid, :rno, :rem)")
            .setParameter("tenant", tenant()).setParameter("dt", date)
            .setParameter("itemId", itemId).setParameter("whId", warehouseId)
            .setParameter("dir", direction).setParameter("qty", qty).setParameter("uc", unitCost)
            .setParameter("tc", totalCost).setParameter("bq", balQty).setParameter("bac", balAvgCost)
            .setParameter("rt", refType).setParameter("rid", refId).setParameter("rno", refNo)
            .setParameter("rem", remarks).executeUpdate();
    }

    public BigDecimal getCurrentStock(Long itemId, Long warehouseId) {
        if (warehouseId == null) warehouseId = 1L;
        List<?> rows = em.createNativeQuery(
            "SELECT qty FROM inv.stock_balance WHERE tenant_id = :tenant AND item_id = :itemId AND warehouse_id = :whId")
            .setParameter("tenant", tenant()).setParameter("itemId", itemId)
            .setParameter("whId", warehouseId).getResultList();
        return rows.isEmpty() ? BigDecimal.ZERO : new BigDecimal(rows.get(0).toString());
    }
	
    // ============================================================
    // RECALCULATE PERIODE — HANYA TRANSAKSI CONFIRMED
    // ============================================================
    private static final int REPLAY_CHUNK_SIZE = 500;

    private static final class ReplayState {
        private BigDecimal qty = BigDecimal.ZERO;
        private BigDecimal value = BigDecimal.ZERO;
    }

    private static final class PeriodState {
        private final BigDecimal beginQty;
        private final BigDecimal beginAvgCost;
        private final BigDecimal beginValue;
        private BigDecimal inQty = BigDecimal.ZERO;
        private BigDecimal inValue = BigDecimal.ZERO;
        private BigDecimal outQty = BigDecimal.ZERO;
        private BigDecimal outValue = BigDecimal.ZERO;
        private BigDecimal runningQty;
        private BigDecimal runningValue;

        private PeriodState(BigDecimal beginQty, BigDecimal beginAvgCost, BigDecimal beginValue) {
            this.beginQty = beginQty;
            this.beginAvgCost = beginAvgCost;
            this.beginValue = beginValue;
            this.runningQty = beginQty;
            this.runningValue = beginValue;
        }
    }

    private static final class SnapshotRow {
        private final Long itemId;
        private final PeriodState state;
        private final BigDecimal endQty;
        private final BigDecimal endValue;
        private final BigDecimal endAvgCost;

        private SnapshotRow(Long itemId, PeriodState state,
                            BigDecimal endQty, BigDecimal endValue, BigDecimal endAvgCost) {
            this.itemId = itemId;
            this.state = state;
            this.endQty = endQty;
            this.endValue = endValue;
            this.endAvgCost = endAvgCost;
        }
    }

    @Transactional
    public java.util.Map<String, Object> recalculatePeriod(
            LocalDate startDate, LocalDate endDate, Long warehouseId) {

        if (warehouseId == null) warehouseId = 1L;
        String period = startDate.toString().substring(0, 7);

        // 1. Ambil item yang punya movement VALID sampai endDate, diurutkan supaya chunk stabil.
        List<?> itemIdRows = em.createNativeQuery(
            "SELECT DISTINCT sm.item_id FROM inv.stock_movement sm " +
            "WHERE sm.tenant_id = :tenant AND sm.warehouse_id = :whId " +
            "AND sm.movement_date <= :endDate " +
            "AND (" + buildValidReferenceFilter("sm") + ") " +
            "ORDER BY sm.item_id")
            .setParameter("tenant", tenant())
            .setParameter("whId", warehouseId)
            .setParameter("endDate", endDate)
            .getResultList();

        List<Long> allItemIds = new ArrayList<>();
        for (Object itemIdObj : itemIdRows) {
            if (itemIdObj != null) allItemIds.add(((Number) itemIdObj).longValue());
        }

        int processed = 0;
        for (int offset = 0; offset < allItemIds.size(); offset += REPLAY_CHUNK_SIZE) {
            int limit = Math.min(offset + REPLAY_CHUNK_SIZE, allItemIds.size());
            List<Long> chunk = allItemIds.subList(offset, limit);

            List<SnapshotRow> snapshots = calculateChunk(chunk, startDate, endDate, warehouseId);
            batchUpsertSnapshots(snapshots, startDate, endDate, warehouseId, period);
            processed += snapshots.size();
        }

        java.util.Map<String, Object> result = new java.util.HashMap<>();
        result.put("period", period);
        result.put("items_processed", processed);
        result.put("message", "Recalculate selesai untuk periode " + period +
            " (hanya transaksi CONFIRMED)");
        return result;
    }

    /**
     * Satu chunk item: replay histori sebelum periode, replay periode, lalu siapkan snapshot.
     * Logika pembulatan sengaja identik dengan implementasi per-item sebelumnya.
     */
    private List<SnapshotRow> calculateChunk(List<Long> itemIds, LocalDate startDate,
                                             LocalDate endDate, Long warehouseId) {
        Map<Long, ReplayState> history = new LinkedHashMap<>();
        for (Long itemId : itemIds) history.put(itemId, new ReplayState());

        List<?> historyRows = em.createNativeQuery(
            "SELECT sm.item_id, sm.direction, sm.qty, sm.unit_cost FROM inv.stock_movement sm " +
            "WHERE sm.tenant_id = :tenant AND sm.warehouse_id = :whId " +
            "AND sm.item_id IN (:itemIds) AND sm.movement_date < :startDate " +
            "AND (" + buildValidReferenceFilter("sm") + ") " +
            "ORDER BY sm.item_id, sm.movement_date, sm.id")
            .setParameter("tenant", tenant())
            .setParameter("whId", warehouseId)
            .setParameter("itemIds", new ArrayList<>(itemIds))
            .setParameter("startDate", startDate)
            .getResultList();

        for (Object rowObj : historyRows) {
            Object[] mov = (Object[]) rowObj;
            ReplayState state = history.get(longValue(mov[0]));
            if (state == null) continue;
            BigDecimal mqty = new BigDecimal(mov[2].toString());

            if ("IN".equals(mov[1].toString())) {
                BigDecimal unitCost = new BigDecimal(mov[3].toString());
                state.qty = state.qty.add(mqty);
                state.value = state.value.add(mqty.multiply(unitCost));
            } else {
                BigDecimal avgCost = state.qty.compareTo(BigDecimal.ZERO) > 0
                    ? state.value.divide(state.qty, 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
                state.qty = state.qty.subtract(mqty);
                state.value = state.value.subtract(mqty.multiply(avgCost));
            }
        }

        Map<Long, PeriodState> periods = new LinkedHashMap<>();
        for (Map.Entry<Long, ReplayState> entry : history.entrySet()) {
            ReplayState state = entry.getValue();
            BigDecimal beginAvgCost = state.qty.compareTo(BigDecimal.ZERO) > 0
                ? state.value.divide(state.qty, 4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
            BigDecimal beginValue = state.qty.multiply(beginAvgCost);
            periods.put(entry.getKey(), new PeriodState(state.qty, beginAvgCost, beginValue));
        }

        List<?> periodRows = em.createNativeQuery(
            "SELECT sm.item_id, sm.direction, sm.qty, sm.unit_cost FROM inv.stock_movement sm " +
            "WHERE sm.tenant_id = :tenant AND sm.warehouse_id = :whId " +
            "AND sm.item_id IN (:itemIds) " +
            "AND sm.movement_date BETWEEN :startDate AND :endDate " +
            "AND (" + buildValidReferenceFilter("sm") + ") " +
            "ORDER BY sm.item_id, sm.movement_date, sm.id")
            .setParameter("tenant", tenant())
            .setParameter("whId", warehouseId)
            .setParameter("itemIds", new ArrayList<>(itemIds))
            .setParameter("startDate", startDate)
            .setParameter("endDate", endDate)
            .getResultList();

        for (Object rowObj : periodRows) {
            Object[] mov = (Object[]) rowObj;
            PeriodState state = periods.get(longValue(mov[0]));
            if (state == null) continue;
            BigDecimal mqty = new BigDecimal(mov[2].toString());

            if ("IN".equals(mov[1].toString())) {
                BigDecimal unitCost = new BigDecimal(mov[3].toString());
                BigDecimal addValue = mqty.multiply(unitCost);
                state.inQty = state.inQty.add(mqty);
                state.inValue = state.inValue.add(addValue);
                state.runningQty = state.runningQty.add(mqty);
                state.runningValue = state.runningValue.add(addValue);
            } else {
                BigDecimal avgCost = state.runningQty.compareTo(BigDecimal.ZERO) > 0
                    ? state.runningValue.divide(state.runningQty, 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
                BigDecimal cogs = mqty.multiply(avgCost);
                state.outQty = state.outQty.add(mqty);
                state.outValue = state.outValue.add(cogs);
                state.runningQty = state.runningQty.subtract(mqty);
                state.runningValue = state.runningValue.subtract(cogs);
            }
        }

        List<SnapshotRow> snapshots = new ArrayList<>();
        for (Map.Entry<Long, PeriodState> entry : periods.entrySet()) {
            PeriodState state = entry.getValue();
            BigDecimal endAvgCost = state.runningQty.compareTo(BigDecimal.ZERO) > 0
                ? state.runningValue.divide(state.runningQty, 4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
            snapshots.add(new SnapshotRow(entry.getKey(), state,
                state.runningQty, state.runningValue, endAvgCost));
        }
        return snapshots;
    }

    /** Satu INSERT multi-row per chunk, bukan satu statement per item. */
    private void batchUpsertSnapshots(List<SnapshotRow> rows, LocalDate startDate, LocalDate endDate,
                                      Long warehouseId, String period) {
        if (rows == null || rows.isEmpty()) return;

        StringBuilder sql = new StringBuilder(
            "INSERT INTO inv.stock_period_snapshot " +
            "(tenant_id, warehouse_id, item_id, period, period_start, period_end, " +
            " begin_qty, begin_avg_cost, begin_value, " +
            " in_qty, in_value, out_qty, out_value, " +
            " end_qty, end_avg_cost, end_value, cogs, recalculated_at) VALUES ");

        Map<String, Object> params = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            SnapshotRow row = rows.get(i);
            PeriodState state = row.state;
            String p = "r" + i + "_";
            if (i > 0) sql.append(", ");
            sql.append("(:").append(p).append("tenant, :").append(p).append("whId, :")
               .append(p).append("itemId, :").append(p).append("period, :")
               .append(p).append("start, :").append(p).append("end, ")
               .append(":").append(p).append("beginQty, :").append(p).append("beginAvg, :")
               .append(p).append("beginValue, ")
               .append(":").append(p).append("inQty, :").append(p).append("inValue, :")
               .append(p).append("outQty, :").append(p).append("outValue, ")
               .append(":").append(p).append("endQty, :").append(p).append("endAvg, :")
               .append(p).append("endValue, :").append(p).append("cogs, NOW())");

            params.put(p + "tenant", tenant());
            params.put(p + "whId", warehouseId);
            params.put(p + "itemId", row.itemId);
            params.put(p + "period", period);
            params.put(p + "start", startDate);
            params.put(p + "end", endDate);
            params.put(p + "beginQty", state.beginQty);
            params.put(p + "beginAvg", state.beginAvgCost);
            params.put(p + "beginValue", state.beginValue);
            params.put(p + "inQty", state.inQty);
            params.put(p + "inValue", state.inValue);
            params.put(p + "outQty", state.outQty);
            params.put(p + "outValue", state.outValue);
            params.put(p + "endQty", row.endQty);
            params.put(p + "endAvg", row.endAvgCost);
            params.put(p + "endValue", row.endValue);
            params.put(p + "cogs", state.outValue);
        }

        sql.append(" ON CONFLICT (tenant_id, warehouse_id, item_id, period) DO UPDATE SET ")
           .append(" begin_qty=EXCLUDED.begin_qty, begin_avg_cost=EXCLUDED.begin_avg_cost, ")
           .append(" begin_value=EXCLUDED.begin_value, in_qty=EXCLUDED.in_qty, ")
           .append(" in_value=EXCLUDED.in_value, out_qty=EXCLUDED.out_qty, ")
           .append(" out_value=EXCLUDED.out_value, end_qty=EXCLUDED.end_qty, ")
           .append(" end_avg_cost=EXCLUDED.end_avg_cost, end_value=EXCLUDED.end_value, ")
           .append(" cogs=EXCLUDED.cogs, recalculated_at=NOW()");

        var query = em.createNativeQuery(sql.toString());
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            query.setParameter(entry.getKey(), entry.getValue());
        }
        query.executeUpdate();
    }

    private String buildValidReferenceFilter(String alias) {
    return "( " +
        // GRN/GRN_REVERSAL/GRN_VOID: valid HANYA jika status GRN asli = CONFIRMED
        "(" + alias + ".reference_type IN ('GRN','GRN_REVERSAL','GRN_VOID') AND EXISTS (" +
        "  SELECT 1 FROM pur.grn_hdr gh WHERE gh.id = " + alias + ".reference_id " +
        "  AND gh.status = 'CONFIRMED')) " +
        " OR " +
        // DO/DO_REVERSAL/DO_VOID: valid HANYA jika status DO asli = CONFIRMED
        "(" + alias + ".reference_type IN ('DO','DO_REVERSAL','DO_VOID') AND EXISTS (" +
        "  SELECT 1 FROM sal.delivery_order_hdr dh WHERE dh.id = " + alias + ".reference_id " +
        "  AND dh.status = 'CONFIRMED')) " +
        // Lain-lain (ADJUSTMENT, TRANSFER, OPNAME): selalu valid
        " OR (" + alias + ".reference_type NOT IN " +
        "     ('GRN','GRN_REVERSAL','GRN_VOID','DO','DO_REVERSAL','DO_VOID')) " +
        ")";
}
}