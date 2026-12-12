package id.analisakoe.pur.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;

@Entity @Table(name = "grn_dtl", schema = "pur")
public class GrnDtl {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "header_id") private GrnHdr header;
    @Column(name = "item_id") private Long itemId;
    @Column(name = "uom_id") private Long uomId;
    @Column(name = "qty_received") private BigDecimal qtyReceived;
    @Column(name = "batch_no") private String batchNo;
    @Column(name = "expired_date") private LocalDate expiredDate;
    
	public Long getId() { return id; }
    public void setHeader(GrnHdr h) { this.header = h; }
    public Long getItemId() { return itemId; } public void setItemId(Long v) { this.itemId = v; }
    public Long getUomId() { return uomId; } public void setUomId(Long v) { this.uomId = v; }
    public BigDecimal getQtyReceived() { return qtyReceived; } public void setQtyReceived(BigDecimal v) { this.qtyReceived = v; }
    public String getBatchNo() { return batchNo; } public void setBatchNo(String v) { this.batchNo = v; }
    public LocalDate getExpiredDate() { return expiredDate; } public void setExpiredDate(LocalDate v) { this.expiredDate = v; }
}