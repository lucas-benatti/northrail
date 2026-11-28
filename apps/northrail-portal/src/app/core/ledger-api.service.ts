import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Observable, switchMap, take, takeWhile, timer } from 'rxjs';

export interface BankAccount {
  id: string;
  accountNumber: string;
  ownerName: string;
  currency: string;
  ledgerBalance: number;
  availableBalance: number;
  status: string;
}

export interface DirectoryAccount {
  id: string;
  accountNumber: string;
  ownerName: string;
}

export interface TransferRecord {
  transferId: string;
  sourceAccountId: string;
  destinationAccountId: string;
  amount: number;
  currency: string;
  status: 'PENDING' | 'SETTLED' | 'REJECTED';
  createdAt: string;
}

@Injectable({ providedIn: 'root' })
export class LedgerApiService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = 'http://localhost:8080/v1';

  getMyAccounts(): Observable<BankAccount[]> {
    return this.http.get<BankAccount[]>(`${this.baseUrl}/accounts`);
  }

  openMyAccount(): Observable<BankAccount> {
    return this.http.post<BankAccount>(`${this.baseUrl}/accounts/onboarding`, {});
  }

  getDirectory(): Observable<DirectoryAccount[]> {
    return this.http.get<DirectoryAccount[]>(`${this.baseUrl}/accounts/directory`);
  }

  getMyTransfers(): Observable<TransferRecord[]> {
    return this.http.get<TransferRecord[]>(`${this.baseUrl}/transfers`);
  }

  initiateTransfer(
    sourceAccountId: string,
    destinationAccountId: string,
    amount: number,
    idempotencyKey: string
  ): Observable<TransferRecord> {
    const headers = new HttpHeaders({ 'Idempotency-Key': idempotencyKey });
    return this.http.post<TransferRecord>(
      `${this.baseUrl}/transfers`,
      { sourceAccountId, destinationAccountId, amount, currency: 'CAD' },
      { headers }
    );
  }

  // ADR-005: Polling reativo limitado (1s) que encerra assim que a transação sai de PENDING
  pollTransferUntilFinalized(transferId: string): Observable<TransferRecord> {
    return timer(500, 1000).pipe(
      switchMap(() => this.http.get<TransferRecord>(`${this.baseUrl}/transfers/${transferId}`)),
      takeWhile((tx) => tx.status === 'PENDING', true),
      take(15)
    );
  }
}