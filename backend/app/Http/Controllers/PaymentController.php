<?php

namespace App\Http\Controllers;

use App\Http\Requests\PaymentStoreRequest;
use App\Http\Resources\OrderResource;
use App\Http\Resources\PaymentResource;
use App\Models\FinanceTransaction;
use App\Models\Order;
use App\Models\Payment;
use App\Traits\ApiResponse;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Support\Facades\DB;

class PaymentController extends Controller
{
    use ApiResponse;

    /**
     * Display a listing of payments with optional filters.
     */
    public function index(Request $request): JsonResponse
    {
        $query = Payment::with(['order:id,kode_pesanan,customer_name,total_price,status', 'user:id,name,role']);

        if ($request->filled('order_id')) {
            $query->where('order_id', $request->query('order_id'));
        }

        if ($request->filled('metode')) {
            $query->where('metode', strtolower($request->query('metode')));
        }

        if ($request->filled('tipe')) {
            $query->where('tipe', strtolower($request->query('tipe')));
        }

        $startDate = $request->query('tanggal_start') ?? $request->query('start_date');
        $endDate = $request->query('tanggal_end') ?? $request->query('end_date');
        $query->dateBetween($startDate, $endDate);

        $totalNominal = (float) (clone $query)->sum('nominal');

        if ($request->boolean('all')) {
            $payments = $query->orderByDesc('tanggal')->orderByDesc('id')->get();
            return $this->success(
                PaymentResource::collection($payments),
                'Daftar pembayaran berhasil diambil.',
                200,
                ['total_nominal' => $totalNominal]
            );
        }

        $perPage = (int) $request->query('per_page', 15);
        $paginator = $query->orderByDesc('tanggal')->orderByDesc('id')->paginate($perPage);

        return response()->json([
            'success' => true,
            'message' => 'Daftar pembayaran berhasil diambil.',
            'data' => PaymentResource::collection($paginator->items()),
            'meta' => [
                'current_page' => $paginator->currentPage(),
                'last_page' => $paginator->lastPage(),
                'per_page' => $paginator->perPage(),
                'total' => $paginator->total(),
                'total_nominal' => $totalNominal,
            ],
        ]);
    }

    /**
     * Display payments for a specific order.
     */
    public function forOrder(Order $order): JsonResponse
    {
        $order->load(['payments.user']);

        return $this->success(
            PaymentResource::collection($order->payments),
            'Daftar pembayaran pesanan berhasil diambil.',
            200,
            [
                'order_id' => $order->id,
                'kode_pesanan' => $order->kode_pesanan,
                'total_price' => (float) $order->total_price,
                'paid_amount' => (float) ($order->paid_amount ?? 0),
                'sisa_pembayaran' => max(0, (float) $order->total_price - (float) ($order->paid_amount ?? 0)),
                'payment_status' => $order->payment_status ?? 'unpaid',
            ]
        );
    }

    /**
     * Store a newly created payment.
     */
    public function store(PaymentStoreRequest $request, ?Order $order = null): JsonResponse
    {
        if (!$order || !$order->exists) {
            $order = Order::findOrFail($request->input('order_id'));
        }

        // Validate that order is not cancelled
        $normalizedStatus = Order::normalizeStatus($order->status);
        if ($normalizedStatus === 'cancelled') {
            return $this->error('Tidak dapat mencatat pembayaran untuk pesanan yang telah dibatalkan.', 422);
        }

        $nominal = (float) $request->input('nominal');
        $currentPaid = (float) $order->payments()->sum('nominal');
        $orderTotal = (float) $order->total_price;
        $remaining = round(max(0, $orderTotal - $currentPaid), 2);

        if ($nominal > $remaining) {
            return $this->error(
                "Nominal pembayaran (Rp " . number_format($nominal, 0, ',', '.') . ") melebihi sisa tagihan pesanan (Rp " . number_format($remaining, 0, ',', '.') . ").",
                422
            );
        }

        $payment = DB::transaction(function () use ($request, $order, $nominal) {
            return $this->createPaymentRecord($order, [
                'nominal' => $nominal,
                'metode' => strtolower($request->input('metode')),
                'tipe' => strtolower($request->input('tipe')),
                'tanggal' => $request->input('tanggal') ?? now()->toDateString(),
                'catatan' => $request->input('catatan'),
                'bukti_bayar' => $request->input('bukti_bayar'),
            ], $request->user()?->id);
        });


        $payment->load(['order', 'user']);

        return $this->success(
            new PaymentResource($payment),
            'Pembayaran berhasil dicatat.',
            201
        );
    }

    /**
     * Display the specified payment.
     */
    public function show(Payment $payment): JsonResponse
    {
        $payment->load(['order', 'user', 'financeTransaction']);

        return $this->success(
            new PaymentResource($payment),
            'Detail pembayaran berhasil diambil.'
        );
    }

    /**
     * Remove the specified payment.
     */
    public function destroy(Request $request, Payment $payment): JsonResponse
    {
        DB::transaction(function () use ($payment) {
            if ($payment->financeTransaction) {
                $payment->financeTransaction->delete();
            }

            $order = $payment->order;
            $payment->delete();

            $order?->recalculatePaymentStatus();
        });

        return $this->success(null, 'Pembayaran berhasil dihapus.');
    }

    /**
     * Public payment confirmation from customer mobile app / checkout tracking.
     * Supports POST /api/orders/pay and POST /api/orders/{idOrCode}/pay.
     */
    // Fitur UAS #1 & #7: sinkronisasi pembayaran lunas otomatis dan URL bukti Supabase dari aplikasi Android.
    public function publicPay(Request $request, ?string $idOrCode = null): JsonResponse
    {
        $lookup = $idOrCode ?: ($request->input('kode_pesanan') ?? $request->input('order_id'));
        if (empty($lookup)) {
            return $this->error('Kode pesanan wajib diisi.', 422);
        }

        $validated = $request->validate([
            'nominal' => ['nullable', 'numeric', 'min:1'],
            'metode' => ['nullable', 'string', 'max:50'],
            'tipe' => ['nullable', 'string', 'max:50'],
            'catatan' => ['nullable', 'string', 'max:500'],
            'bukti_bayar' => ['nullable', 'string', 'max:255'],
        ]);

        $order = is_numeric($lookup)
            ? Order::find((int) $lookup)
            : Order::where('kode_pesanan', $lookup)->first();

        if (!$order) {
            return $this->error('Pesanan tidak ditemukan.', 404);
        }

        if (Order::normalizeStatus($order->status) === 'cancelled') {
            return $this->error('Tidak dapat memproses pembayaran untuk pesanan yang telah dibatalkan.', 422);
        }

        $rawMethod = strtolower(trim((string) ($validated['metode'] ?? 'transfer')));
        $metode = match (true) {
            str_contains($rawMethod, 'qris') => 'qris',
            str_contains($rawMethod, 'cash') || str_contains($rawMethod, 'tunai') => 'cash',
            str_contains($rawMethod, 'transfer') || str_contains($rawMethod, 'bca') || str_contains($rawMethod, 'bank') => 'transfer',
            in_array($rawMethod, ['debit', 'kartu_kredit'], true) => $rawMethod,
            default => 'transfer',
        };

        $rawTipe = strtolower(trim((string) ($validated['tipe'] ?? 'lunas')));
        $tipe = in_array($rawTipe, ['dp', 'lunas', 'cicilan', 'pelunasan'], true) ? $rawTipe : 'lunas';

        $currentPaid = (float) $order->payments()->sum('nominal');
        $orderTotal = (float) $order->total_price;
        $remaining = round(max(0, $orderTotal - $currentPaid), 2);
        $buktiBayar = $validated['bukti_bayar'] ?? null;

        if ($remaining <= 0) {
            if (!empty($buktiBayar)) {
                $latestPayment = $order->payments()->latest('id')->first();
                if ($latestPayment) {
                    $latestPayment->update(['bukti_bayar' => $buktiBayar]);
                }
            }

            $order->recalculatePaymentStatus();
            $order->load(['items.product', 'payments']);

            return $this->success(
                new OrderResource($order),
                'Bukti pembayaran pesanan berhasil disinkronkan.'
            );
        }

        $nominal = isset($validated['nominal'])
            ? min((float) $validated['nominal'], $remaining)
            : $remaining;

        DB::transaction(function () use ($order, $nominal, $metode, $tipe, $validated, $buktiBayar) {
            $this->createPaymentRecord($order, [
                'nominal' => $nominal,
                'metode' => $metode,
                'tipe' => $tipe,
                'tanggal' => now()->toDateString(),
                'catatan' => $validated['catatan'] ?? 'Pembayaran dari Aplikasi Mobile',
                'bukti_bayar' => $buktiBayar,
            ]);
        });

        $order->refresh()->load(['items.product', 'payments']);

        return $this->success(
            new OrderResource($order),
            'Konfirmasi pembayaran berhasil dicatat.'
        );
    }

    /**
     * Persist a payment row, recalculate order status, and create matching income ledger entry.
     */
    private function createPaymentRecord(Order $order, array $data, ?int $userId = null): Payment
    {
        $payment = Payment::create([
            'order_id' => $order->id,
            'user_id' => $userId,
            'nominal' => $data['nominal'],
            'metode' => $data['metode'],
            'tipe' => $data['tipe'],
            'tanggal' => $data['tanggal'],
            'catatan' => $data['catatan'] ?? null,
            'bukti_bayar' => $data['bukti_bayar'] ?? null,
        ]);

        // Auto-update order payment status & paid amount
        $order->recalculatePaymentStatus();

        $extraNote = !empty($data['catatan']) ? ": {$data['catatan']}" : '';
        FinanceTransaction::create([
            'tipe' => 'pemasukan',
            'nominal' => $data['nominal'],
            'kategori' => 'Penjualan',
            'catatan' => "Pembayaran {$data['tipe']} ({$data['metode']}) pesanan {$order->kode_pesanan}{$extraNote}",
            'tanggal' => $data['tanggal'],
            'user_id' => $userId,
            'order_id' => $order->id,
            'payment_id' => $payment->id,
        ]);

        return $payment;
    }
}
