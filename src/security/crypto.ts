import type { FinoraSnapshot } from '../domain/types';
import { runReconciliationAudit } from '../domain/financialEngine';

export interface FinoraBackupEnvelope {
  format: 'FINORA_BACKUP';
  schemaVersion: number;
  appVersion: string;
  exportedAt: number;
  currency: 'IDR';
  encrypted: boolean;
  kdf?: 'PBKDF2-HMAC-SHA256';
  iterations?: number;
  saltBase64?: string;
  ivBase64?: string;
  cipher?: 'AES-256-GCM';
  checksumSha256: string;
  payloadJson?: string;
  ciphertextBase64?: string;
}

const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder();

function toBase64(bytes: Uint8Array): string {
  if (typeof Buffer !== 'undefined') {
    return Buffer.from(bytes).toString('base64');
  }
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

function fromBase64(b64: string): Uint8Array {
  if (typeof Buffer !== 'undefined') {
    return new Uint8Array(Buffer.from(b64, 'base64'));
  }
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function toHex(buffer: ArrayBuffer): string {
  const bytes = new Uint8Array(buffer);
  return Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

function getSubtleCrypto(): SubtleCrypto {
  const c = globalThis.crypto;
  if (!c?.subtle) {
    throw new Error('WebCrypto API tidak tersedia pada lingkungan ini.');
  }
  return c.subtle;
}

export function generateRandomBytes(length: number): Uint8Array {
  const out = new Uint8Array(length);
  globalThis.crypto.getRandomValues(out);
  return out;
}

export async function sha256Hex(input: string): Promise<string> {
  const subtle = getSubtleCrypto();
  const digest = await subtle.digest('SHA-256', textEncoder.encode(input));
  return toHex(digest);
}

/**
 * Hashes a 6-digit PIN using PBKDF2-HMAC-SHA256 (100,000 iterations, 16-byte random salt).
 * Never stores plaintext PINs.
 */
export async function hashPinPBKDF2(
  pin: string,
  existingSaltBase64?: string,
): Promise<{ hashBase64: string; saltBase64: string }> {
  if (!/^\d{4,8}$/.test(pin)) {
    throw new Error('PIN harus terdiri dari 4 hingga 8 digit angka.');
  }
  const subtle = getSubtleCrypto();
  const saltBytes = existingSaltBase64 ? fromBase64(existingSaltBase64) : generateRandomBytes(16);
  const keyMaterial = await subtle.importKey(
    'raw',
    textEncoder.encode(pin),
    'PBKDF2',
    false,
    ['deriveBits'],
  );
  const derived = await subtle.deriveBits(
    {
      name: 'PBKDF2',
      salt: saltBytes.buffer as ArrayBuffer,
      iterations: 100_000,
      hash: 'SHA-256',
    },
    keyMaterial,
    256,
  );
  return {
    hashBase64: toBase64(new Uint8Array(derived)),
    saltBase64: toBase64(saltBytes),
  };
}

export async function verifyPinPBKDF2(
  candidatePin: string,
  storedHashBase64: string,
  storedSaltBase64: string,
): Promise<boolean> {
  if (!/^\d{4,8}$/.test(candidatePin)) return false;
  const { hashBase64 } = await hashPinPBKDF2(candidatePin, storedSaltBase64);
  if (hashBase64.length !== storedHashBase64.length) return false;
  let diff = 0;
  for (let i = 0; i < hashBase64.length; i++) {
    diff |= hashBase64.charCodeAt(i) ^ storedHashBase64.charCodeAt(i);
  }
  return diff === 0;
}

async function deriveAesKey(passphrase: string, saltBytes: Uint8Array, iterations = 120_000): Promise<CryptoKey> {
  const subtle = getSubtleCrypto();
  const baseKey = await subtle.importKey(
    'raw',
    textEncoder.encode(passphrase),
    'PBKDF2',
    false,
    ['deriveKey'],
  );
  return subtle.deriveKey(
    {
      name: 'PBKDF2',
      salt: saltBytes.buffer as ArrayBuffer,
      iterations,
      hash: 'SHA-256',
    },
    baseKey,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt'],
  );
}

/**
 * Exports a versioned, checksum-verified, optionally AES-256-GCM encrypted backup envelope.
 */
export async function createBackupEnvelope(
  snapshot: FinoraSnapshot,
  passphrase?: string,
): Promise<FinoraBackupEnvelope> {
  const sanitizedSnapshot: FinoraSnapshot = {
    ...snapshot,
    settings: {
      ...snapshot.settings,
      // Do not export volatile lockout state or raw PIN hashes across device backups
      pinFailedAttempts: 0,
      pinLockedUntilMillis: null,
    },
  };
  const payloadJson = JSON.stringify(sanitizedSnapshot);
  const checksumSha256 = await sha256Hex(payloadJson);
  const exportedAt = Date.now();

  if (passphrase && passphrase.trim().length > 0) {
    if (passphrase.trim().length < 6) {
      throw new Error('Kata sandi cadangan minimal 6 karakter.');
    }
    const salt = generateRandomBytes(16);
    const iv = generateRandomBytes(12);
    const iterations = 120_000;
    const key = await deriveAesKey(passphrase, salt, iterations);
    const subtle = getSubtleCrypto();
    const encryptedBuffer = await subtle.encrypt(
      { name: 'AES-GCM', iv: iv.buffer as ArrayBuffer },
      key,
      textEncoder.encode(payloadJson),
    );
    return {
      format: 'FINORA_BACKUP',
      schemaVersion: 2,
      appVersion: '2.0.0',
      exportedAt,
      currency: 'IDR',
      encrypted: true,
      kdf: 'PBKDF2-HMAC-SHA256',
      iterations,
      saltBase64: toBase64(salt),
      ivBase64: toBase64(iv),
      cipher: 'AES-256-GCM',
      checksumSha256,
      ciphertextBase64: toBase64(new Uint8Array(encryptedBuffer)),
    };
  }

  return {
    format: 'FINORA_BACKUP',
    schemaVersion: 2,
    appVersion: '2.0.0',
    exportedAt,
    currency: 'IDR',
    encrypted: false,
    checksumSha256,
    payloadJson,
  };
}

export interface BackupValidationResult {
  valid: boolean;
  envelope?: FinoraBackupEnvelope;
  snapshot?: FinoraSnapshot;
  recordCount: number;
  error?: string;
}

/**
 * Validates format, decrypts if encrypted, checks SHA-256 integrity,
 * verifies schema & ledger consistency BEFORE replacing active database.
 */
export async function validateAndParseBackupEnvelope(
  rawJson: string,
  passphrase?: string,
): Promise<BackupValidationResult> {
  let envelope: FinoraBackupEnvelope;
  try {
    envelope = JSON.parse(rawJson) as FinoraBackupEnvelope;
  } catch {
    return { valid: false, recordCount: 0, error: 'Berkas cadangan bukan JSON yang valid.' };
  }

  if (envelope.format !== 'FINORA_BACKUP' || typeof envelope.schemaVersion !== 'number') {
    return { valid: false, recordCount: 0, error: 'Format header cadangan FINORA tidak dikenali.' };
  }
  if (envelope.schemaVersion > 2) {
    return {
      valid: false,
      recordCount: 0,
      error: `Versi skema cadangan (${envelope.schemaVersion}) lebih baru dari aplikasi ini.`,
    };
  }

  let payloadJson = '';
  if (envelope.encrypted) {
    if (!passphrase || passphrase.trim().length === 0) {
      return {
        valid: false,
        envelope,
        recordCount: 0,
        error: 'Cadangan ini terenkripsi. Masukkan kata sandi cadangan untuk membuka.',
      };
    }
    if (!envelope.saltBase64 || !envelope.ivBase64 || !envelope.ciphertextBase64) {
      return { valid: false, recordCount: 0, error: 'Metadata enkripsi cadangan tidak lengkap.' };
    }
    try {
      const salt = fromBase64(envelope.saltBase64);
      const iv = fromBase64(envelope.ivBase64);
      const cipherBytes = fromBase64(envelope.ciphertextBase64);
      const key = await deriveAesKey(passphrase, salt, envelope.iterations ?? 120_000);
      const subtle = getSubtleCrypto();
      const decrypted = await subtle.decrypt(
        { name: 'AES-GCM', iv: iv.buffer as ArrayBuffer },
        key,
        cipherBytes.buffer as ArrayBuffer,
      );
      payloadJson = textDecoder.decode(decrypted);
    } catch {
      return {
        valid: false,
        envelope,
        recordCount: 0,
        error: 'Kata sandi salah atau berkas cadangan terenkripsi telah rusak.',
      };
    }
  } else {
    if (!envelope.payloadJson) {
      return { valid: false, recordCount: 0, error: 'Muatan data cadangan kosong.' };
    }
    payloadJson = envelope.payloadJson;
  }

  const computedHash = await sha256Hex(payloadJson);
  if (computedHash !== envelope.checksumSha256) {
    return {
      valid: false,
      envelope,
      recordCount: 0,
      error: 'Pemeriksaan integritas SHA-256 gagal: berkas telah berubah atau korup.',
    };
  }

  let snapshot: FinoraSnapshot;
  try {
    snapshot = JSON.parse(payloadJson) as FinoraSnapshot;
  } catch {
    return { valid: false, recordCount: 0, error: 'Isi snapshot di dalam cadangan korup.' };
  }

  if (
    !Array.isArray(snapshot.accounts) ||
    !Array.isArray(snapshot.categories) ||
    !Array.isArray(snapshot.transactions) ||
    !Array.isArray(snapshot.ledgerEntries) ||
    !snapshot.settings
  ) {
    return { valid: false, recordCount: 0, error: 'Struktur tabel pada cadangan tidak lengkap.' };
  }

  const audit = runReconciliationAudit(snapshot);
  if (!audit.isHealthy) {
    return {
      valid: false,
      envelope,
      recordCount: 0,
      error: `Validasi konsistensi buku besar gagal (${audit.issues[0]?.description ?? 'data tidak konsisten'}).`,
    };
  }

  const recordCount =
    snapshot.accounts.length +
    snapshot.transactions.length +
    snapshot.budgets.length +
    snapshot.savingsGoals.length +
    snapshot.debts.length;

  return {
    valid: true,
    envelope,
    snapshot,
    recordCount,
  };
}
