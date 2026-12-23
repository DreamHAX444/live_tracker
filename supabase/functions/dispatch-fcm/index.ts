// Phase 2b — Edge Function: dispatch-fcm
// Deploy with: supabase functions deploy dispatch-fcm --no-verify-jwt
// Contract: docs/gemini-phase2-verification.md §5.1, §8 #1 (DATA-ONLY trackers), #5 (soft-purge), #7 (TTL/collapse)
// Logging: ERRORS ONLY — zero PII, zero FCM tokens, zero full payloads (protects 1 GB/mo Logs Ingest cap).

import { createClient } from "jsr:@supabase/supabase-js@2";

const VALID_COLLAPSE_KEYS = new Set(["wake", "media", "probe", "cmd"]);
const MAX_DATA_BYTES = 4096;

type WebhookPayload = {
  type: "INSERT";
  schema: "public";
  table: "device_commands" | "geofence_events";
  record: Record<string, unknown>;
  old_record: null;
};

type FcmTokenRow = { id: string; fcm_token: string };

type ServiceAccount = {
  project_id: string;
  client_email: string;
  private_key: string;
  token_uri?: string;
};

function jsonResponse(body: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function timingSafeEqualStr(a: string, b: string): boolean {
  const enc = new TextEncoder();
  const ab = enc.encode(a);
  const bb = enc.encode(b);
  const maxLen = Math.max(ab.length, bb.length);
  let diff = ab.length ^ bb.length;
  for (let i = 0; i < maxLen; i++) {
    diff |= (ab[i] ?? 0) ^ (bb[i] ?? 0);
  }
  return diff === 0;
}

function base64UrlEncode(bytes: Uint8Array): string {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function pemToArrayBuffer(pem: string): ArrayBuffer {
  const clean = pem
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  const bin = atob(clean);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes.buffer;
}

async function getFcmAccessToken(sa: ServiceAccount): Promise<string> {
  const nowSec = Math.floor(Date.now() / 1000);
  const header = base64UrlEncode(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claim = base64UrlEncode(
    new TextEncoder().encode(
      JSON.stringify({
        iss: sa.client_email,
        scope: "https://www.googleapis.com/auth/firebase.messaging",
        aud: sa.token_uri ?? "https://oauth2.googleapis.com/token",
        iat: nowSec,
        exp: nowSec + 3600,
      }),
    ),
  );
  const signingInput = `${header}.${claim}`;
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToArrayBuffer(sa.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const sig = new Uint8Array(
    await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(signingInput)),
  );
  const jwt = `${signingInput}.${base64UrlEncode(sig)}`;

  const tokenRes = await fetch(sa.token_uri ?? "https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: jwt,
    }),
  });
  if (!tokenRes.ok) {
    throw new Error(`FCM_OAUTH_FAILED_${tokenRes.status}`);
  }
  const tokenJson = await tokenRes.json() as { access_token?: string };
  if (!tokenJson.access_token) {
    throw new Error("FCM_OAUTH_EMPTY_TOKEN");
  }
  return tokenJson.access_token;
}

function isUnregisteredResponse(status: number, bodyText: string): boolean {
  if (status !== 404) return false;
  try {
    const parsed = JSON.parse(bodyText) as {
      error?: { details?: Array<{ errorCode?: string }> };
    };
    return (parsed.error?.details ?? []).some((d) => d.errorCode === "UNREGISTERED");
  } catch {
    console.error("dispatch-fcm: failed to parse FCM 404 body");
    return false;
  }
}

function stringifyDataMap(obj: Record<string, unknown>): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(obj)) {
    if (v === null || v === undefined) continue;
    out[k] = typeof v === "string" ? v : JSON.stringify(v);
  }
  return out;
}

async function sendFcmDataMessage(
  projectId: string,
  accessToken: string,
  token: string,
  data: Record<string, string>,
  ttlSeconds: number,
  collapseKey?: string,
): Promise<{ status: number; bodyText: string }> {
  const android: Record<string, unknown> = {
    priority: "high",
    ttl: `${Math.max(1, Math.floor(ttlSeconds))}s`,
  };
  if (collapseKey) {
    android.collapse_key = collapseKey;
  }
  const res = await fetch(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json",
    },
    // DATA-ONLY message to trackers (§8 #1): no notification block.
    body: JSON.stringify({
      message: {
        token,
        data,
        android,
      },
    }),
  });
  const bodyText = await res.text();
  return { status: res.status, bodyText };
}

function isValidWebhookPayload(raw: unknown): raw is WebhookPayload {
  if (!raw || typeof raw !== "object") return false;
  const p = raw as Record<string, unknown>;
  return (
    p.type === "INSERT" &&
    p.schema === "public" &&
    (p.table === "device_commands" || p.table === "geofence_events") &&
    p.old_record === null &&
    !!p.record &&
    typeof p.record === "object"
  );
}

function resolveAdminSupabaseKey(): { key: string; source: string } {
  const secretKeysRaw = Deno.env.get("SUPABASE_SECRET_KEYS") ?? "";
  if (secretKeysRaw) {
    try {
      const parsed = JSON.parse(secretKeysRaw) as Record<string, unknown>;
      const defaultKey = typeof parsed["default"] === "string" ? parsed["default"] : "";
      if (defaultKey) {
        return { key: defaultKey, source: "SUPABASE_SECRET_KEYS[default]" };
      }
      const firstKey = Object.entries(parsed).find(
        ([, val]) => typeof val === "string" && val.length > 0,
      );
      if (firstKey) {
        return { key: firstKey[1] as string, source: `SUPABASE_SECRET_KEYS[${firstKey[0]}]` };
      }
    } catch {
      console.error("dispatch-fcm: failed to parse SUPABASE_SECRET_KEYS JSON");
    }
  }
  const legacyKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  if (legacyKey) {
    return { key: legacyKey, source: "SUPABASE_SERVICE_ROLE_KEY" };
  }
  return { key: "", source: "MISSING" };
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return jsonResponse({
      ok: false,
      table: "",
      record_id: "",
      sent_count: 0,
      purged_count: 0,
      failed_count: 0,
      skipped: false,
      error_code: "INVALID_PAYLOAD",
    }, 400);
  }

  const expectedSecret = Deno.env.get("FCM_WEBHOOK_SECRET") ?? "";
  const providedSecret = req.headers.get("X-Webhook-Secret") ?? "";
  if (!expectedSecret || !providedSecret || !timingSafeEqualStr(expectedSecret, providedSecret)) {
    return jsonResponse({
      ok: false,
      table: "",
      record_id: "",
      sent_count: 0,
      purged_count: 0,
      failed_count: 0,
      skipped: false,
      error_code: "UNAUTHORIZED",
    }, 401);
  }

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return jsonResponse({
      ok: false,
      table: "",
      record_id: "",
      sent_count: 0,
      purged_count: 0,
      failed_count: 0,
      skipped: false,
      error_code: "INVALID_PAYLOAD",
    }, 400);
  }

  if (!isValidWebhookPayload(body)) {
    return jsonResponse({
      ok: false,
      table: "",
      record_id: "",
      sent_count: 0,
      purged_count: 0,
      failed_count: 0,
      skipped: false,
      error_code: "INVALID_PAYLOAD",
    }, 400);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const { key: serviceKey, source: keySource } = resolveAdminSupabaseKey();
  const projectId = Deno.env.get("FIREBASE_PROJECT_ID") ?? "";
  const saRaw = Deno.env.get("FIREBASE_SERVICE_ACCOUNT_JSON") ?? "";

  if (!supabaseUrl || !serviceKey || !projectId || !saRaw) {
    console.error("dispatch-fcm: missing required env configuration", { keySource });
    return jsonResponse({
      ok: false,
      table: body.table,
      record_id: String(body.record.id ?? ""),
      sent_count: 0,
      purged_count: 0,
      failed_count: 0,
      skipped: false,
      error_code: "FCM_CONFIG_MISSING",
    }, 500);
  }

  console.log("dispatch-fcm: admin client key source =", keySource);
  const admin = createClient(supabaseUrl, serviceKey, { auth: { persistSession: false } });
  const recordId = String(body.record.id ?? "");

  let tokens: FcmTokenRow[] = [];
  let data: Record<string, string> = {};
  let ttlSeconds = 60;
  let collapseKey: string | undefined = undefined;
  let targetTable: "device_push_tokens" | "controller_installations" = "device_push_tokens";

  if (body.table === "device_commands") {
    const rec = body.record;
    const state = String(rec.state ?? "");
    const deviceId = String(rec.device_id ?? "");
    const key = String(rec.collapse_key ?? "");
    const expiresAtMs = Date.parse(String(rec.expires_at ?? ""));
    const nowMs = Date.now();

    if (!recordId || !deviceId || !VALID_COLLAPSE_KEYS.has(key) || Number.isNaN(expiresAtMs)) {
      return jsonResponse({
        ok: false,
        table: body.table,
        record_id: recordId,
        sent_count: 0,
        purged_count: 0,
        failed_count: 0,
        skipped: false,
        error_code: "INVALID_PAYLOAD",
      }, 400);
    }

    if (state !== "PENDING") {
      return jsonResponse({
        ok: true,
        table: body.table,
        record_id: recordId,
        sent_count: 0,
        purged_count: 0,
        failed_count: 0,
        skipped: true,
        skip_reason: "STATE_NOT_PENDING",
      });
    }

    const remainingSecs = Math.floor((expiresAtMs - nowMs) / 1000);
    if (remainingSecs <= 0) {
      return jsonResponse({
        ok: true,
        table: body.table,
        record_id: recordId,
        sent_count: 0,
        purged_count: 0,
        failed_count: 0,
        skipped: true,
        skip_reason: "EXPIRED_COMMAND",
        error_code: "EXPIRED_COMMAND",
      });
    }

    // §8 #7: TTL 30s for 'media', 60s for 'wake'|'probe'|'cmd' (capped to expires_at - now)
    const maxTtl = key === "media" ? 30 : 60;
    ttlSeconds = Math.min(maxTtl, remainingSecs);
    collapseKey = key;
    targetTable = "device_push_tokens";

    data = stringifyDataMap({
      kind: "command",
      command_id: recordId,
      device_id: deviceId,
      command_type: rec.command_type,
      collapse_key: key,
      state_seq: rec.state_seq,
      expires_at: rec.expires_at,
      payload: rec.payload ?? {},
    });

    const { data: rows, error } = await admin
      .from("device_push_tokens")
      .select("id, fcm_token")
      .eq("device_id", deviceId)
      .eq("is_active", true);

    if (error) {
      console.error("dispatch-fcm: token lookup failed", error.code);
      return jsonResponse({
        ok: false,
        table: body.table,
        record_id: recordId,
        sent_count: 0,
        purged_count: 0,
        failed_count: 0,
        skipped: false,
        error_code: "FCM_UPSTREAM_ERROR",
      }, 502);
    }
    tokens = (rows ?? []) as FcmTokenRow[];
  } else {
    // geofence_events -> controllers (Owner + users with can_geofences on device_id)
    // §8 #7: OMIT collapse_key so distinct crossings never collapse!
    const rec = body.record;
    const deviceId = String(rec.device_id ?? "");
    const geofenceId = String(rec.geofence_id ?? "");
    const transition = String(rec.transition ?? "");
    const crossedAt = String(rec.crossed_at ?? "");

    if (!recordId || !deviceId || !geofenceId || !transition || !crossedAt) {
      return jsonResponse({
        ok: false,
        table: body.table,
        record_id: recordId,
        sent_count: 0,
        purged_count: 0,
        failed_count: 0,
        skipped: false,
        error_code: "INVALID_PAYLOAD",
      }, 400);
    }

    targetTable = "controller_installations";
    ttlSeconds = 60;
    collapseKey = undefined;

    data = stringifyDataMap({
      kind: "geofence_event",
      event_id: recordId,
      device_id: deviceId,
      geofence_id: geofenceId,
      transition,
      crossed_at: crossedAt,
      lat: rec.lat,
      lng: rec.lng,
    });

    const [{ data: owners, error: ownerErr }, { data: permUsers, error: permErr }] = await Promise.all([
      admin.from("profiles").select("id").eq("role", "owner"),
      admin
        .from("user_device_permissions")
        .select("user_id")
        .eq("device_id", deviceId)
        .eq("can_geofences", true),
    ]);
    if (ownerErr || permErr) {
      console.error("dispatch-fcm: recipient lookup failed", ownerErr?.code ?? permErr?.code);
      return jsonResponse({
        ok: false,
        table: body.table,
        record_id: recordId,
        sent_count: 0,
        purged_count: 0,
        failed_count: 0,
        skipped: false,
        error_code: "FCM_UPSTREAM_ERROR",
      }, 502);
    }

    const userIds = Array.from(
      new Set([
        ...(owners ?? []).map((r) => String(r.id)),
        ...(permUsers ?? []).map((r) => String(r.user_id)),
      ]),
    );

    if (userIds.length > 0) {
      const { data: rows, error } = await admin
        .from("controller_installations")
        .select("id, fcm_token")
        .in("user_id", userIds)
        .is("revoked_at", null)
        .eq("fcm_token_is_active", true)
        .not("fcm_token", "is", null);

      if (error) {
        console.error("dispatch-fcm: controller token lookup failed", error.code);
        return jsonResponse({
          ok: false,
          table: body.table,
          record_id: recordId,
          sent_count: 0,
          purged_count: 0,
          failed_count: 0,
          skipped: false,
          error_code: "FCM_UPSTREAM_ERROR",
        }, 502);
      }
      tokens = (rows ?? []) as FcmTokenRow[];
    }
  }

  const dataBytes = new TextEncoder().encode(JSON.stringify(data)).length;
  if (dataBytes > MAX_DATA_BYTES) {
    return jsonResponse({
      ok: false,
      table: body.table,
      record_id: recordId,
      sent_count: 0,
      purged_count: 0,
      failed_count: 0,
      skipped: false,
      error_code: "PAYLOAD_TOO_LARGE",
    }, 422);
  }

  if (tokens.length === 0) {
    return jsonResponse({
      ok: true,
      table: body.table,
      record_id: recordId,
      sent_count: 0,
      purged_count: 0,
      failed_count: 0,
      skipped: true,
      skip_reason: "NO_ACTIVE_TOKENS",
      error_code: "NO_ACTIVE_TOKENS",
    });
  }

  let sa: ServiceAccount;
  try {
    sa = JSON.parse(saRaw) as ServiceAccount;
  } catch {
    console.error("dispatch-fcm: invalid service account JSON");
    return jsonResponse({
      ok: false,
      table: body.table,
      record_id: recordId,
      sent_count: 0,
      purged_count: 0,
      failed_count: tokens.length,
      skipped: false,
      error_code: "FCM_CONFIG_MISSING",
    }, 500);
  }

  let accessToken: string;
  try {
    accessToken = await getFcmAccessToken(sa);
  } catch (err) {
    console.error("dispatch-fcm: oauth error", err instanceof Error ? err.message : "unknown");
    return jsonResponse({
      ok: false,
      table: body.table,
      record_id: recordId,
      sent_count: 0,
      purged_count: 0,
      failed_count: tokens.length,
      skipped: false,
      error_code: "FCM_CONFIG_MISSING",
    }, 500);
  }

  let sentCount = 0;
  let purgedCount = 0;
  let failedCount = 0;
  const nowIso = new Date().toISOString();

  for (const row of tokens) {
    try {
      const { status, bodyText } = await sendFcmDataMessage(
        projectId,
        accessToken,
        row.fcm_token,
        data,
        ttlSeconds,
        collapseKey,
      );
      if (status >= 200 && status < 300) {
        sentCount++;
        if (targetTable === "device_push_tokens") {
          const { error: updErr } = await admin
            .from("device_push_tokens")
            .update({ last_used_at: nowIso })
            .eq("id", row.id);
          if (updErr) {
            console.error("dispatch-fcm: last_used_at update failed", updErr.code);
          }
        }
      } else if (isUnregisteredResponse(status, bodyText)) {
        const { error: purgeErr } = targetTable === "device_push_tokens"
          ? await admin
            .from("device_push_tokens")
            .update({ is_active: false, purged_at: nowIso, purged_reason: "UNREGISTERED_404" })
            .eq("id", row.id)
          : await admin
            .from("controller_installations")
            .update({ fcm_token_is_active: false })
            .eq("id", row.id);
        if (purgeErr) {
          failedCount++;
          console.error("dispatch-fcm: token purge update failed", purgeErr.code);
        } else {
          purgedCount++;
        }
      } else {
        failedCount++;
        console.error("dispatch-fcm: upstream non-2xx", status);
      }
    } catch {
      failedCount++;
      console.error("dispatch-fcm: fetch exception");
    }
  }

  const allFailed = sentCount === 0 && purgedCount === 0 && failedCount > 0;
  return jsonResponse(
    {
      ok: !allFailed,
      table: body.table,
      record_id: recordId,
      sent_count: sentCount,
      purged_count: purgedCount,
      failed_count: failedCount,
      skipped: false,
      ...(allFailed ? { error_code: "FCM_UPSTREAM_ERROR" } : {}),
    },
    allFailed ? 502 : 200,
  );
});
