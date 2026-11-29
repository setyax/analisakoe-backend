/*
 * Helper preview pajak. Semua perhitungan final tetap dilakukan server.
 * File ini hanya mengirim nominal/tipe pajak dan menampilkan hasilnya.
 */
(function () {
    'use strict';

    function contextPath() {
        if (window.ERP_CONTEXT_PATH !== undefined) return window.ERP_CONTEXT_PATH.replace(/\/$/, '');
        return window.location.pathname.indexOf('/api/') === 0 ? '/api' : '';
    }

    async function preview(taxType, amounts, taxRate) {
        const params = new URLSearchParams();
        params.set('taxType', taxType || 'NO_TAX');
        (amounts || []).forEach(function (value) {
            params.append('amounts', String(value));
        });
        if (taxRate !== null && taxRate !== undefined && taxRate !== '') {
            params.set('taxRate', String(taxRate));
        }

        const url = contextPath() + '/ui/sales/tax/preview?' + params.toString();
        const response = await fetch(url, {
            method: 'GET',
            credentials: 'same-origin',
            headers: { 'Accept': 'application/json' }
        });
        if (!response.ok) throw new Error('Preview pajak gagal (HTTP ' + response.status + ')');

        const data = await response.json();
        if (!data.ok) throw new Error(data.message || 'Preview pajak gagal');
        return data;
    }

    window.ErpTaxPreview = { preview: preview };
})();
