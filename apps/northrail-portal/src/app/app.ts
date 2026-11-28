import { Component, OnInit, inject, signal } from '@angular/core';
import { CommonModule, CurrencyPipe, DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { AuthService } from './core/auth.service';
import {
  BankAccount,
  DirectoryAccount,
  LedgerApiService,
  TransferRecord
} from './core/ledger-api.service'

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, FormsModule, CurrencyPipe, DatePipe],
  template: `
    <div class="min-h-screen bg-slate-950 text-slate-100 font-sans">
      <!-- Top Navigation Bar -->
      <header class="border-b border-slate-800 bg-slate-900/80 backdrop-blur px-6 py-4">
        <div class="max-w-6xl mx-auto flex items-center justify-between">
          <div class="flex items-center gap-3">
            <div class="w-9 h-9 rounded-lg bg-emerald-500 flex items-center justify-center font-bold text-slate-950">
              NR
            </div>
            <div>
              <h1 class="text-lg font-semibold tracking-tight">NorthRail RTR</h1>
              <p class="text-xs text-slate-400">Real-Time Payment & AML Settlement Engine</p>
            </div>
          </div>

          @if (auth.isAuthenticated()) {
            <div class="flex items-center gap-4">
              <div class="text-right">
                <p class="text-sm font-medium text-slate-200">{{ auth.userProfile()?.name }}</p>
                <p class="text-xs text-emerald-400 font-mono">OAuth2 PKCE • In-Memory Token</p>
              </div>
              <button
                (click)="auth.logout()"
                class="px-3.5 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-sm font-medium transition">
                Sign Out
              </button>
            </div>
          }
        </div>
      </header>

      <!-- Main Content -->
      <main class="max-w-6xl mx-auto px-6 py-8">
        @if (!auth.isAuthenticated()) {
          <div class="max-w-lg mx-auto mt-16 p-8 rounded-2xl bg-slate-900 border border-slate-800 text-center shadow-xl">
            <span class="inline-block px-3 py-1 rounded-full text-xs font-medium bg-emerald-500/10 text-emerald-400 border border-emerald-500/20 mb-4">
              Canadian Real-Time Rail Simulation
            </span>
            <h2 class="text-2xl font-bold mb-3">Zero-Trust Banking Portal</h2>
            <p class="text-slate-400 text-sm mb-6 leading-relaxed">
              Authenticate via Keycloak OIDC (Authorization Code + PKCE) to manage CAD accounts,
              initiate real-time double-entry transfers, and observe live Kafka AML fraud settlement.
            </p>
            <button
              (click)="auth.login()"
              class="w-full py-3 px-4 rounded-xl bg-emerald-500 hover:bg-emerald-400 text-slate-950 font-semibold transition cursor-pointer">
              Sign in with Keycloak SSO
            </button>
            <p class="mt-4 text-xs text-slate-500">
              Demo credentials: <code class="text-slate-300">alice / alice123</code> or <code class="text-slate-300">bob / bob123</code>
            </p>
          </div>
        } @else {
          <!-- Account Overview -->
          <section class="mb-8">
            <div class="flex items-center justify-between mb-4">
              <h2 class="text-lg font-semibold text-slate-200">My CAD Accounts</h2>
              @if (accounts().length === 0) {
                <button
                  (click)="openDemoAccount()"
                  [disabled]="loading()"
                  class="px-4 py-2 rounded-lg bg-emerald-500 hover:bg-emerald-400 text-slate-950 text-sm font-semibold transition">
                  + Open Chequing Account (CAD $15,000 Welcome)
                </button>
              }
            </div>

            <div class="grid grid-cols-1 md:grid-cols-2 gap-4">
              @for (acc of accounts(); track acc.id) {
                <div class="p-6 rounded-2xl bg-slate-900 border border-slate-800">
                  <div class="flex items-center justify-between mb-4">
                    <div>
                      <span class="text-xs font-mono text-slate-400">{{ acc.accountNumber }}</span>
                      <h3 class="text-base font-semibold text-slate-100">{{ acc.ownerName }}</h3>
                    </div>
                    <span class="px-2.5 py-1 rounded-full text-xs font-medium bg-emerald-500/10 text-emerald-400">
                      {{ acc.status }}
                    </span>
                  </div>

                  <div class="grid grid-cols-2 gap-4 pt-4 border-t border-slate-800/80">
                    <div>
                      <p class="text-xs text-slate-400 mb-1">Available Balance</p>
                      <p class="text-2xl font-bold text-emerald-400">
                        {{ acc.availableBalance | currency:'CAD':'symbol-narrow':'1.2-2' }}
                      </p>
                    </div>
                    <div>
                      <p class="text-xs text-slate-400 mb-1">Ledger Balance (Settled)</p>
                      <p class="text-2xl font-bold text-slate-200">
                        {{ acc.ledgerBalance | currency:'CAD':'symbol-narrow':'1.2-2' }}
                      </p>
                    </div>
                  </div>
                </div>
              }
            </div>
          </section>

          <!-- Transfer Form + Live Settlement Feed -->
          @if (accounts().length > 0) {
            <div class="grid grid-cols-1 lg:grid-cols-12 gap-6">
              <!-- Send Money Form -->
              <section class="lg:col-span-5 p-6 rounded-2xl bg-slate-900 border border-slate-800 h-fit">
                <h2 class="text-lg font-semibold mb-1">Send Real-Time Transfer</h2>
                <p class="text-xs text-slate-400 mb-5">
                  Protected by Idempotency-Key, BOLA ownership checks & Redis rate limiting.
                </p>

                <form (ngSubmit)="submitTransfer()" class="space-y-4">
                  <div>
                    <label class="block text-xs font-medium text-slate-400 mb-1">From Account</label>
                    <select
                      [(ngModel)]="selectedSourceId"
                      name="sourceAccount"
                      class="w-full px-3 py-2.5 rounded-lg bg-slate-950 border border-slate-700 text-sm">
                      @for (acc of accounts(); track acc.id) {
                        <option [value]="acc.id">{{ acc.accountNumber }} ({{ acc.availableBalance | currency:'CAD' }})</option>
                      }
                    </select>
                  </div>

                  <div>
                    <label class="block text-xs font-medium text-slate-400 mb-1">Recipient Account</label>
                    <select
                      [(ngModel)]="selectedDestId"
                      name="destAccount"
                      class="w-full px-3 py-2.5 rounded-lg bg-slate-950 border border-slate-700 text-sm">
                      <option value="" disabled>Select recipient...</option>
                      @for (rec of recipients(); track rec.id) {
                        @if (rec.id !== selectedSourceId) {
                          <option [value]="rec.id">{{ rec.ownerName }} — {{ rec.accountNumber }}</option>
                        }
                      }
                    </select>
                  </div>

                  <div>
                    <label class="block text-xs font-medium text-slate-400 mb-1">Amount (CAD)</label>
                    <input
                      type="number"
                      step="0.01"
                      min="0.01"
                      [(ngModel)]="transferAmount"
                      name="amount"
                      class="w-full px-3 py-2.5 rounded-lg bg-slate-950 border border-slate-700 text-sm"
                      placeholder="250.00" />
                    <p class="text-[11px] text-slate-500 mt-1">
                      AML Rules: Single tx &ge; $10,000 or 10-min velocity &gt; $9,500 triggers auto-rejection.
                    </p>
                  </div>

                  @if (errorMessage()) {
                    <div class="p-3 rounded-lg bg-rose-500/10 border border-rose-500/30 text-xs text-rose-300">
                      {{ errorMessage() }}
                    </div>
                  }

                  <button
                    type="submit"
                    [disabled]="submitting() || !selectedDestId || transferAmount <= 0"
                    class="w-full py-2.5 px-4 rounded-xl bg-emerald-500 hover:bg-emerald-400 disabled:opacity-40 text-slate-950 font-semibold text-sm transition cursor-pointer">
                    {{ submitting() ? 'Submitting to Ledger...' : 'Send CAD Instantly' }}
                  </button>
                </form>
              </section>

              <!-- Live Transfers Table -->
              <section class="lg:col-span-7 p-6 rounded-2xl bg-slate-900 border border-slate-800">
                <div class="flex items-center justify-between mb-4">
                  <div>
                    <h2 class="text-lg font-semibold">Live Settlement Ledger</h2>
                    <p class="text-xs text-slate-400">Real-time status updates via Kafka & RxJS polling</p>
                  </div>
                  <button
                    (click)="refreshDashboard()"
                    class="px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-xs font-medium">
                    Refresh
                  </button>
                </div>

                @if (transfers().length === 0) {
                  <p class="text-sm text-slate-500 py-8 text-center">No transfers recorded yet.</p>
                } @else {
                  <div class="space-y-3">
                    @for (tx of transfers(); track tx.transferId) {
                      <div class="p-4 rounded-xl bg-slate-950/70 border border-slate-800 flex items-center justify-between">
                        <div>
                          <div class="flex items-center gap-2">
                            <span class="font-mono text-xs text-slate-400">{{ tx.transferId.slice(0, 8) }}...</span>
                            <span class="text-xs text-slate-500">• {{ tx.createdAt | date:'mediumTime' }}</span>
                          </div>
                          <p class="text-base font-semibold mt-0.5">
                            {{ tx.amount | currency:'CAD':'symbol-narrow':'1.2-2' }}
                          </p>
                        </div>

                        <div>
                          @switch (tx.status) {
                            @case ('PENDING') {
                              <span class="px-3 py-1 rounded-full text-xs font-semibold bg-amber-500/15 text-amber-300 border border-amber-500/30 animate-pulse">
                                PENDING AML CHECK
                              </span>
                            }
                            @case ('SETTLED') {
                              <span class="px-3 py-1 rounded-full text-xs font-semibold bg-emerald-500/15 text-emerald-300 border border-emerald-500/30">
                                SETTLED
                              </span>
                            }
                            @case ('REJECTED') {
                              <span class="px-3 py-1 rounded-full text-xs font-semibold bg-rose-500/15 text-rose-300 border border-rose-500/30">
                                REJECTED (COMPENSATED)
                              </span>
                            }
                          }
                        </div>
                      </div>
                    }
                  </div>
                }
              </section>
            </div>
          }
        }
      </main>
    </div>
  `
})
export class AppComponent implements OnInit {
  readonly auth = inject(AuthService);
  private readonly api = inject(LedgerApiService);

  readonly accounts = signal<BankAccount[]>([]);
  readonly recipients = signal<DirectoryAccount[]>([]);
  readonly transfers = signal<TransferRecord[]>([]);
  readonly loading = signal(false);
  readonly submitting = signal(false);
  readonly errorMessage = signal<string | null>(null);

  selectedSourceId = '';
  selectedDestId = '';
  transferAmount = 250;

  async ngOnInit(): Promise<void> {
    await this.auth.handleCallbackIfPresent();
    if (this.auth.isAuthenticated()) {
      await this.refreshDashboard();
    }
  }

  async openDemoAccount(): Promise<void> {
    this.loading.set(true);
    try {
      await firstValueFrom(this.api.openMyAccount());
      await this.refreshDashboard();
    } finally {
      this.loading.set(false);
    }
  }

  async refreshDashboard(): Promise<void> {
    const [accs, dir, txs] = await Promise.all([
      firstValueFrom(this.api.getMyAccounts()),
      firstValueFrom(this.api.getDirectory()),
      firstValueFrom(this.api.getMyTransfers())
    ]);
    this.accounts.set(accs);
    this.recipients.set(dir);
    this.transfers.set(txs);

    if (accs.length > 0 && !this.selectedSourceId) {
      this.selectedSourceId = accs[0].id;
    }
  }

  async submitTransfer(): Promise<void> {
    this.errorMessage.set(null);
    this.submitting.set(true);

    try {
      const idempotencyKey = crypto.randomUUID();
      const pendingTx = await firstValueFrom(
        this.api.initiateTransfer(
          this.selectedSourceId,
          this.selectedDestId,
          this.transferAmount,
          idempotencyKey
        )
      );

      // Adiciona imediatamente como PENDING na lista e atualiza saldos (available caiu, ledger intacto)
      this.transfers.update((list) => [pendingTx, ...list]);
      this.accounts.set(await firstValueFrom(this.api.getMyAccounts()));

      // Inicia Short Polling reativo até o Kafka/Fraud finalizar (SETTLED ou REJECTED)
      this.api.pollTransferUntilFinalized(pendingTx.transferId).subscribe({
        next: (updatedTx) => {
          this.transfers.update((list) =>
            list.map((item) => (item.transferId === updatedTx.transferId ? updatedTx : item))
          );
        },
        complete: async () => {
          await this.refreshDashboard();
        }
      });
    } catch (err: any) {
      this.errorMessage.set(
        err?.error?.detail ?? 'Transfer failed. Check balance or rate limit (max 5 tx / 10s).'
      );
    } finally {
      this.submitting.set(false);
    }
  }
}