// Phase 5c (C6) — Deferred Storage API cleanup Edge Function: cleanup-ephemeral-transfers
// Deletes objects in `ephemeral-transfers` older than 1 hour.
// Auth: requires Authorization: Bearer <CLEANUP_WEBHOOK_SECRET or SUPABASE_SERVICE_ROLE_KEY>.
// Logging: ERRORS ONLY — zero signed URLs, zero JWTs, zero PII.
// Deployment to live Supabase project is an owner step (no secrets committed).

import { createClient } from "jsr:@supabase/supabase-js@2";

const BUCKET = "ephemeral-transfers";
const MAX_AGE_MS = 60 * 60 * 1000; // 1 hour
const PAGE_LIMIT = 100;

function jsonResponse(body: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

const encoder = new TextEncoder();

function timingSafeEqual(a: string, b: string): boolean {
  const bytesA = encoder.encode(a);
  const bytesB = encoder.encode(b);
  const len = Math.max(bytesA.length, bytesB.length);
  let diff = bytesA.length ^ bytesB.length;
  for (let i = 0; i < len; i++) {
    diff |= (bytesA[i] ?? 0) ^ (bytesB[i] ?? 0);
  }
  return diff === 0;
}

function isAuthorized(authHeader: string, cleanupSecret: string, serviceKey: string): boolean {
  if (!authHeader.startsWith("Bearer ")) return false;
  const token = authHeader.slice("Bearer ".length).trim();
  if (!token) return false;
  const matchesCleanup = cleanupSecret.length > 0 && timingSafeEqual(token, cleanupSecret);
  const matchesService = serviceKey.length > 0 && timingSafeEqual(token, serviceKey);
  return matchesCleanup || matchesService;
}

type StorageItem = { name?: string | null; created_at?: string | null };

async function listAll(
  admin: ReturnType<typeof createClient>,
  prefix: string,
): Promise<{ items: StorageItem[]; error: { message: string } | null }> {
  const items: StorageItem[] = [];
  let offset = 0;
  while (true) {
    const { data, error } = await admin.storage
      .from(BUCKET)
      .list(prefix, { limit: PAGE_LIMIT, offset });
    if (error) {
      return { items, error };
    }
    const page = data ?? [];
    items.push(...page);
    if (page.length < PAGE_LIMIT) {
      return { items, error: null };
    }
    offset += PAGE_LIMIT;
  }
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return jsonResponse({ ok: false, error_code: "INVALID_REQUEST", message: "Method must be POST." }, 400);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  const cleanupSecret = Deno.env.get("CLEANUP_WEBHOOK_SECRET") ?? "";
  const authHeader = req.headers.get("Authorization") ?? "";

  if (!supabaseUrl || !serviceKey) {
    console.error("cleanup-ephemeral-transfers: missing env config");
    return jsonResponse({ ok: false, error_code: "CONFIG_ERROR", message: "Server configuration error." }, 500);
  }

  if (!isAuthorized(authHeader, cleanupSecret, serviceKey)) {
    return jsonResponse({ ok: false, error_code: "UNAUTHORIZED", message: "Invalid bearer token." }, 401);
  }

  const admin = createClient(supabaseUrl, serviceKey, { auth: { persistSession: false } });
  const cutoffMs = Date.now() - MAX_AGE_MS;
  const toDelete: string[] = [];

  const { items: deviceDirs, error: rootErr } = await listAll(admin, "");
  if (rootErr) {
    console.error("cleanup-ephemeral-transfers: root list failed", rootErr.message);
    return jsonResponse({ ok: false, error_code: "LIST_FAILED", message: "Failed to list bucket root." }, 500);
  }

  for (const deviceDir of deviceDirs) {
    if (!deviceDir.name) continue;
    const { items: transferDirs, error: devErr } = await listAll(admin, deviceDir.name);
    if (devErr) {
      console.error("cleanup-ephemeral-transfers: device list failed", devErr.message);
      continue;
    }
    for (const transferDir of transferDirs) {
      if (!transferDir.name) continue;
      const prefix = `${deviceDir.name}/${transferDir.name}`;
      const { items: files, error: fileErr } = await listAll(admin, prefix);
      if (fileErr) {
        console.error("cleanup-ephemeral-transfers: transfer list failed", fileErr.message);
        continue;
      }
      for (const file of files) {
        const createdMs = file.created_at ? Date.parse(file.created_at) : NaN;
        if (Number.isFinite(createdMs) && createdMs < cutoffMs && file.name) {
          toDelete.push(`${prefix}/${file.name}`);
        }
      }
    }
  }

  let deletedCount = 0;
  for (let i = 0; i < toDelete.length; i += PAGE_LIMIT) {
    const batch = toDelete.slice(i, i + PAGE_LIMIT);
    const { error: rmErr } = await admin.storage.from(BUCKET).remove(batch);
    if (rmErr) {
      console.error("cleanup-ephemeral-transfers: remove batch failed", rmErr.message);
    } else {
      deletedCount += batch.length;
    }
  }

  return jsonResponse({
    ok: true,
    bucket: BUCKET,
    scanned_expired: toDelete.length,
    deleted: deletedCount,
  });
});
