import { Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';

export interface UserProfile {
    sub: string;
    username: string;
    name: string;
    roles: string[];
}

@Injectable({ providedIn: 'root' })
export class AuthService {
    private readonly http = inject(HttpClient);

    private readonly keycloakUrl = 'http://localhost:8180/realms/northrail/protocol/openid-connect';
    private readonly clientId = 'northrail-portal';
    private readonly redirectUri = 'http://localhost:4200';

    // Token armazenado ESTRITAMENTE em memória (ADR-005 — proteção contra XSS)
    private readonly accessTokenSignal = signal<string | null>(null);

    readonly isAuthenticated = computed(() => this.accessTokenSignal() !== null);
    readonly userProfile = computed<UserProfile | null>(() => {
        const token = this.accessTokenSignal();
        if (!token) return null;
        try {
            const payload = JSON.parse(atob(token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')));
            return {
                sub: payload.sub,
                username: payload.preferred_username ?? 'customer',
                name: payload.name ?? payload.preferred_username ?? 'NorthRail Client',
                roles: payload.realm_access?.roles ?? []
            };
        } catch {
            return null;
        }
    });

    getAccessToken(): string | null {
        return this.accessTokenSignal();
    }

    async handleCallbackIfPresent(): Promise<void> {
        const params = new URLSearchParams(window.location.search);
        const code = params.get('code');
        const state = params.get('state');
        const savedState = sessionStorage.getItem('nr_pkce_state');
        const verifier = sessionStorage.getItem('nr_pkce_verifier');

        if (!code || !state || state !== savedState || !verifier) {
            return;
        }

        sessionStorage.removeItem('nr_pkce_state');
        sessionStorage.removeItem('nr_pkce_verifier');
        window.history.replaceState({}, document.title, '/');

        const body = new HttpParams()
            .set('grant_type', 'authorization_code')
            .set('client_id', this.clientId)
            .set('code', code)
            .set('redirect_uri', this.redirectUri)
            .set('code_verifier', verifier);

        const response = await firstValueFrom(
            this.http.post<{ access_token: string }>(`${this.keycloakUrl}/token`, body.toString(), {
                headers: new HttpHeaders({ 'Content-Type': 'application/x-www-form-urlencoded' })
            })
        );

        this.accessTokenSignal.set(response.access_token);
    }

    async login(): Promise<void> {
        const verifier = this.generateRandomString(64);
        const state = this.generateRandomString(32);
        const challenge = await this.sha256Base64Url(verifier);

        sessionStorage.setItem('nr_pkce_verifier', verifier);
        sessionStorage.setItem('nr_pkce_state', state);

        const authUrl = new URL(`${this.keycloakUrl}/auth`);
        authUrl.searchParams.set('client_id', this.clientId);
        authUrl.searchParams.set('response_type', 'code');
        authUrl.searchParams.set('scope', 'openid profile email');
        authUrl.searchParams.set('redirect_uri', this.redirectUri);
        authUrl.searchParams.set('state', state);
        authUrl.searchParams.set('code_challenge', challenge);
        authUrl.searchParams.set('code_challenge_method', 'S256');

        window.location.href = authUrl.toString();
    }

    logout(): void {
        this.accessTokenSignal.set(null);
        const logoutUrl = new URL(`${this.keycloakUrl}/logout`);
        logoutUrl.searchParams.set('client_id', this.clientId);
        logoutUrl.searchParams.set('post_logout_redirect_uri', this.redirectUri);
        window.location.href = logoutUrl.toString();
    }

    private generateRandomString(length: number): string {
        const array = new Uint8Array(length);
        crypto.getRandomValues(array);
        return this.base64UrlEncode(array);
    }

    private async sha256Base64Url(plain: string): Promise<string> {
        const data = new TextEncoder().encode(plain);
        const digest = await crypto.subtle.digest('SHA-256', data);
        return this.base64UrlEncode(new Uint8Array(digest));
    }

    private base64UrlEncode(bytes: Uint8Array): string {
        let binary = '';
        for (const byte of bytes) {
            binary += String.fromCharCode(byte);
        }
        return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    }
}