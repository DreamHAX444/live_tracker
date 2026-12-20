// Phase 2b — Edge Function: create-ephemeral-transfer-url
// Deploy with JWT verification ON (default).
// Contract: docs/gemini-phase2-verification.md §5.2 & §8 #10 (45_000_000 bytes decimal cap)
// Logging: ERRORS ONLY — zero signed URLs, zero JWTs, zero PII.

import { createClient } from "jsr:@supabase/supabase-js@2";

const BUCKET = "ephemeral-transfers";
const MAX_BYTES = 45_000_000;
const EXPIRES_IN_SECONDS = 600;
const QUOTA_GUARD_BYTES = 800_000_000; // 800 MB guard under 1 GB Free Storage cap
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const FILENAME_RE = /^[A-Za-z0-9._-]{1,128}$/;
const OBJECT_PATH_RE = /^[0-9a-f-]{36}\/[0-9a-f-]{36}\/[A-Za-z0-9._-]{1,128}$/i;

type TransferRequest = {
  device_id: string;
  transfer_id: string;
  filename: string;
  mode: "upload" | "download";
  content_length_bytes: number;
};

function jsonResponse(body: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function errResponse(errorCode: string, message: string, status: number): Response {
  return jsonResponse({ ok: false, error_code: errorCode, message }, status);
}

function extractExpFromSignedUrl(signedUrl: string): number | null {
  try {
    const parsed = new URL(signedUrl);
    const token = parsed.searchParams.get("token");
    if (!token) return null;
    const parts = token.split(".");
    if (parts.length !== 3) return null;
    const b64 = parts[1].replace(/-/g, "+").replace(/_/g, "/");
    const padded = b64 + "=".repeat((4 - (b64.length % 4)) % 4);
    const payload = JSON.parse(atob(padded)) as { exp?: unknown };
    return typeof payload.exp === "number" && Number.isFinite(payload.exp)
      ? Math.floor(payload.exp)
      : null;
  } catch {
    return null;
  }
}

function parseRequest(raw: unknown): TransferRequest | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const allowed = new Set(["device_id", "transfer_id", "filename", "mode", "content_length_bytes"]);
  for (const k of Object.keys(obj)) {
    if (!allowed.has(k)) return null;
  }
  const deviceId = obj.device_id;
  const transferId = obj.transfer_id;
  const filename = obj.filename;
  const mode = obj.mode;
  const size = obj.content_length_bytes;
  if (
    typeof deviceId !== "string" || !UUID_RE.test(deviceId) ||
    typeof transferId !== "string" || !UUID_RE.test(transferId) ||
    typeof filename !== "string" || !FILENAME_RE.test(filename) ||
    filename === "." || filename.includes("..") ||
    (mode !== "upload" && mode !== "download") ||
    typeof size !== "number" || !Number.isInteger(size) || size < 1
  ) {
    return null;
  }
  return {
    device_id: deviceId.toLowerCase(),
    transfer_id: transferId.toLowerCase(),
    filename,
    mode,
    content_length_bytes: size,
  };
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return errResponse("INVALID_REQUEST", "Method must be POST.", 400);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const publishableKey = Deno.env.get("SUPABASE_ANON_KEY") ?? "";
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  const authHeader = req.headers.get("Authorization") ?? "";

  if (!supabaseUrl || !publishableKey || !serviceKey) {
    console.error("create-ephemeral-transfer-url: missing env config");
    return errResponse("SIGNING_FAILED", "Server configuration error.", 500);
  }

  if (!authHeader.startsWith("Bearer ")) {
    return errResponse("UNAUTHORIZED", "Missing bearer token.", 401);
  }

  // Validate caller JWT using user-scoped client
  const userClient = createClient(supabaseUrl, publishableKey, {
    global: { headers: { Authorization: authHeader } },
    auth: { persistSession: false },
  });
  const { data: userData, error: userErr } = await userClient.auth.getUser();
  if (userErr || !userData?.user) {
    return errResponse("UNAUTHORIZED", "Invalid or expired JWT.", 401);
  }
  const user = userData.user;

  let rawBody: unknown;
  try {
    rawBody = await req.json();
  } catch {
    return errResponse("INVALID_REQUEST", "Body must be valid JSON.", 400);
  }

  const parsed = parseRequest(rawBody);
  if (!parsed) {
    return errResponse("INVALID_REQUEST", "Request body does not match schema.", 400);
  }

  if (parsed.content_length_bytes > MAX_BYTES) {
    return errResponse(
      "FILE_TOO_LARGE_USE_DRIVE",
      "File exceeds 45 MB ephemeral limit; use Google Drive relay.",
      413,
    );
  }

  const objectPath = `${parsed.device_id}/${parsed.transfer_id}/${parsed.filename}`;
  if (!OBJECT_PATH_RE.test(objectPath) || objectPath.includes("..")) {
    return errResponse("INVALID_OBJECT_PATH", "Invalid object path.", 400);
  }

  const admin = createClient(supabaseUrl, serviceKey, { auth: { persistSession: false } });

  // Authorize caller: enrolled non-revoked tracker matching device_id OR owner OR user with can_files
  const isAnonymous = user.is_anonymous === true;
  if (isAnonymous) {
    const { data: dev } = await admin
      .from("devices")
      .select("id, enrolled_at, revoked_at")
      .eq("id", parsed.device_id)
      .eq("auth_user_id", user.id)
      .maybeSingle();

    if (!dev || !dev.enrolled_at || dev.revoked_at) {
      return errResponse("REVOKED_IDENTITY", "Tracker is not enrolled or has been revoked.", 403);
    }
  } else {
    const { data: profile } = await admin
      .from("profiles")
      .select("role")
      .eq("id", user.id)
      .maybeSingle();

    const { data: activeCtrl } = await admin
      .from("controller_installations")
      .select("id")
      .eq("user_id", user.id)
      .is("revoked_at", null)
      .limit(1)
      .maybeSingle();

    if (!profile || !activeCtrl) {
      return errResponse("REVOKED_IDENTITY", "No active controller installation found.", 403);
    }

    if (profile.role !== "owner") {
      const { data: perm } = await admin
        .from("user_device_permissions")
        .select("can_files")
        .eq("user_id", user.id)
        .eq("device_id", parsed.device_id)
        .maybeSingle();

      if (!perm?.can_files) {
        return errResponse("FORBIDDEN_NO_FILES_PERMISSION", "Missing can_files permission.", 403);
      }
    }
  }

  if (parsed.mode === "download") {
    const { data: info, error: infoErr } = await admin.storage
      .from(BUCKET)
      .info(objectPath);

    if (infoErr || !info) {
      return errResponse("OBJECT_NOT_FOUND", "Transfer object not found.", 404);
    }
    const rawSize = Number(info.size ?? 0);
    if (!Number.isFinite(rawSize) || rawSize > MAX_BYTES) {
      return errResponse(
        "FILE_TOO_LARGE_USE_DRIVE",
        "Stored object exceeds 45 MB limit.",
        413,
      );
    }
  } else {
    // Upload quota guard (800 MB of 1 GB Free Storage cap) via service_role-only RPC
    const { data: usedRaw, error: quotaErr } = await admin.rpc("get_ephemeral_bucket_bytes");
    if (quotaErr) {
      console.error("create-ephemeral-transfer-url: quota check failed", quotaErr.code);
      return errResponse("SIGNING_FAILED", "Failed to verify storage quota.", 500);
    }
    const usedBytes = Number(usedRaw ?? 0);
    if (!Number.isFinite(usedBytes)) {
      console.error("create-ephemeral-transfer-url: non-finite quota result");
      return errResponse("SIGNING_FAILED", "Failed to verify storage quota.", 500);
    }
    if (usedBytes + parsed.content_length_bytes > QUOTA_GUARD_BYTES) {
      return errResponse(
        "STORAGE_QUOTA_GUARD",
        "Ephemeral bucket is near the 1 GB Free tier limit.",
        429,
      );
    }
  }

  let signedUrl: string;
  // Note: Supabase Storage createSignedUrl accepts expiresIn=600 (10m).
  // createSignedUploadUrl has a hardcoded 2h (7200s) TTL in supabase-js with no expiresIn arg.
  const maxAllowedTtl = parsed.mode === "upload" ? 7200 : EXPIRES_IN_SECONDS;
  if (parsed.mode === "upload") {
    const { data: signed, error: signErr } = await admin.storage
      .from(BUCKET)
      .createSignedUploadUrl(objectPath, { upsert: false });

    if (signErr || !signed?.signedUrl) {
      console.error("create-ephemeral-transfer-url: upload sign failed", signErr?.message);
      return errResponse("SIGNING_FAILED", "Failed to sign upload URL.", 500);
    }
    signedUrl = signed.signedUrl;
  } else {
    const { data: signed, error: signErr } = await admin.storage
      .from(BUCKET)
      .createSignedUrl(objectPath, EXPIRES_IN_SECONDS);

    if (signErr || !signed?.signedUrl) {
      console.error("create-ephemeral-transfer-url: download sign failed", signErr?.message);
      return errResponse("SIGNING_FAILED", "Failed to sign download URL.", 500);
    }
    signedUrl = signed.signedUrl;
  }

  const nowSec = Math.floor(Date.now() / 1000);
  const exp = extractExpFromSignedUrl(signedUrl);
  // Mandatory numeric exp claim assertion (§5.2)
  if (exp === null || exp <= nowSec || exp > nowSec + maxAllowedTtl + 5) {
    console.error("create-ephemeral-transfer-url: invalid exp claim");
    return errResponse("SIGNING_FAILED", "Signed URL token missing valid numeric exp claim.", 500);
  }

  return jsonResponse({
    ok: true,
    mode: parsed.mode,
    bucket: BUCKET,
    object_path: objectPath,
    signed_url: signedUrl,
    exp,
    expires_at: new Date(exp * 1000).toISOString(),
    expires_in_seconds: maxAllowedTtl,
    max_bytes: MAX_BYTES,
  });
});
