package id.analisakoe.inv.entity;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;

@Entity @Table(name = "stock_transfer_dtl", schema = "inv")
public class StockTransferDtl {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "header_id") private StockTransferHdr header;
    private Long itemId;
    private Long uomId;
    private BigDecimal qty;
    @Column(name = "transferred_cost") private BigDecimal transferredCost;

    public StockTransferHdr getHeader() { return header; } public void setHeader(StockTransferHdr v) { this.header = v; }
    public Long getItemId() { return itemId; } public void setItemId(Long v) { this.itemId = v; }
    public Long getUomId() { return uomId; } public void setUomId(Long v) { this.uomId = v; }
    public BigDecimal getQty() { return qty; } public void setQty(BigDecimal v) { this.qty = v; }
    public BigDecimal getTransferredCost() { return transferredCost; } public void setTransferredCost(BigDecimal v) { this.transferredCost = v; }
}