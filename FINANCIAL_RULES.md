# Aturan Akuntansi & Rumus Keuangan FINORA (v1.1)

## 1. Presisi Moneter

- Seluruh nilai Rupiah disimpan sebagai bilangan bulat integer (`Long` di Kotlin, integer aman di TypeScript).
- Penggunaan `Float` atau `Double` untuk kalkulasi nominal keuangan **dilarang**.
- Rasio, suku bunga tahunan (APR), dan persentase dihitung menggunakan basis poin integer (`10.000 bps = 100%`, mis. `2.400 bps = 24%`).

## 2. Pemetaan Buku Besar Ganda (*Double-Entry*)

Setiap transaksi aktif wajib menghasilkan total **Debit == Kredit**:

| Aktivitas | Debit | Kredit | Dampak Arus Kas | Dampak Kekayaan Bersih |
| :--- | :--- | :--- | :--- | :--- |
| Saldo Awal (`OPENING_BALANCE`) | `ASSET_CASH` | `EQUITY_OPENING` | Rp0 | Menetapkan baseline |
| Pemasukan (`INCOME`) | `ASSET_CASH` | `REVENUE_INCOME` | `+` Pemasukan | `+` Bertambah |
| Pengeluaran (`EXPENSE`) | `EXPENSE_OUTFLOW` | `ASSET_CASH` | `-` Pengeluaran | `-` Berkurang |
| **Pengembalian Dana (`REFUND`)** | **`ASSET_CASH`** | **`EXPENSE_OUTFLOW`** | **`+` Mengurangi Beban Neto** | **`+` Memulihkan Kas** |
| Transfer (`TRANSFER`) | `ASSET_CASH` (Tujuan) | `ASSET_CASH` (Sumber) | Rp0 (Netral) | Rp0 (Netral) |
| Pinjaman Diterima (`DEBT_BORROW`) | `ASSET_CASH` | `LIABILITY_DEBT` | Rp0 (Netral) | Rp0 (Netral) |
| Cicilan Pokok Utang (`DEBT_REPAY_PRINCIPAL`) | `LIABILITY_DEBT` | `ASSET_CASH` | Rp0 (Netral) | Rp0 (Netral) |
| Bunga Utang (`DEBT_INTEREST_PAID`) | `EXPENSE_OUTFLOW` | `ASSET_CASH` | `-` Pengeluaran | `-` Berkurang |
| Piutang Diberikan (`DEBT_LEND`) | `ASSET_RECEIVABLE` | `ASSET_CASH` | Rp0 (Netral) | Rp0 (Netral) |
| Pelunasan Piutang (`RECEIVABLE_REPAY_PRINCIPAL`) | `ASSET_CASH` | `ASSET_RECEIVABLE` | Rp0 (Netral) | Rp0 (Netral) |
| Bunga Piutang (`RECEIVABLE_INTEREST_RECEIVED`) | `ASSET_CASH` | `REVENUE_INCOME` | `+` Pemasukan | `+` Bertambah |
| Alokasi Tabungan Virtual (`SAVINGS_ALLOCATION`) | `VIRTUAL_SAVINGS_MEMO` | `VIRTUAL_SAVINGS_MEMO` | Rp0 (Netral) | Rp0 (Netral) |

## 3. Aturan Khusus `REFUND` & Perencanaan v1.1

- **`REFUND` Tidak Menggelembungkan Pemasukan**: *Refund* mengurangi `EXPENSE_OUTFLOW` neto (baik pada Ringkasan Periode, Rincian Kategori, Rata-rata Pengeluaran Esensial M18, maupun Anggaran M05) dan memulihkan kas akun penerima tanpa menambah `totalIncome`. Total *refund* tertaut dicegah agar tidak melebihi nominal transaksi asal (`alreadyRefunded + amt <= parent.amount`).
- **Pembayaran Langganan M16**: *Tandai Lunas* membuat transaksi `EXPENSE` tertaut `subscriptionBillId` dengan kunci idempoten `sub:{id}:{cycleKey}` sehingga satu siklus tagihan tidak pernah terbayar dua kali meskipun dipicu ulang lewat notifikasi (M23).
- **Kalender Keuangan M17**: Menggabungkan 6 sumber agenda secara *read-only* tanpa menulis duplikat ke buku besar.
- **Perkiraan Arus Kas M19**: Menggunakan kas tersedia + jadwal terkonfirmasi + estimasi variabel historis (setelah memperhitungkan *refund*) sambil mengecualikan transfer internal antar-akun milik sendiri.
- **Histori Kekayaan Bersih M20**: Snapshot `ACTUAL` ditandai `isStale = true` secara otomatis jika terdapat transaksi *backdated* (`dateMillis <= snapshot.timestamp`) yang dibuat, diedit, atau dihapus sesudah snapshot dicatat.
- **Simulasi Pelunasan Utang M21**: Menghitung urutan *Snowball* (sisa pokok terkecil), *Avalanche* (bunga tertinggi), atau *Custom Priority* secara deterministik tanpa memodifikasi saldo akun maupun `debts`.

## 4. Rumus Baku

- **Saldo Akun**: `Sum(DEBIT ASSET_CASH) - Sum(CREDIT ASSET_CASH)` untuk entri aktif (`isReversed = false`).
- **Total Kas Tersedia**: Jumlah saldo akun aktif dan tidak diarsipkan.
- **Total Aset**: `Jumlah Saldo Seluruh Akun Milik Sendiri + Total Piutang Aktif` (alokasi tabungan virtual tidak pernah ditambahkan ke Total Aset).
- **Total Liabilitas**: `Total Pokok Utang Aktif`.
- **Kekayaan Bersih (*Net Worth*)**: `Total Aset - Total Liabilitas`.
- **Pengeluaran Neto**: `(Pengeluaran + Bunga Utang) - Total Refund`.
- **Arus Kas Bersih**: `(Pemasukan + Bunga Piutang) - Pengeluaran Neto`.
- **Sisa Anggaran**: `Batas Anggaran - Pengeluaran Neto Memenuhi Syarat`.
- **Utilisasi Anggaran**: `(Pengeluaran Neto Memenuhi Syarat × 10.000) / Batas Anggaran`.
