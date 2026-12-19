// 秘密マスク: ログ本文・API 応答・監査記録に秘密が含まれないよう置換する。
// 秘密の実値は画面・ログ・API へ出さないこと。

function escapeRegExp(text) {
  return text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function buildLiteralPatterns(literalSecrets) {
  const secrets = (Array.isArray(literalSecrets) ? literalSecrets : [])
    .filter((s) => typeof s === 'string' && s.length > 1)
    .sort((a, b) => b.length - a.length);
  return secrets.map((s) => new RegExp(escapeRegExp(s), 'g'));
}

export function createMasker({ literalSecrets = [] } = {}) {
  const literalPatterns = buildLiteralPatterns(literalSecrets);

  function mask(text) {
    if (typeof text !== 'string') {
      return text;
    }
    let out = text;

    // 1) 実値そのものを最優先で置換する。
    for (const pattern of literalPatterns) {
      out = out.replace(pattern, '[REDACTED_LITERAL]');
    }

    // 2) PRIVATE KEY ブロック（BEGIN/END は大文字小文字を無視する）。
    out = out.replace(
      /-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----/gi,
      '[REDACTED_KEY]',
    );
    out = out.replace(/-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*/gi, '[REDACTED_KEY]');

    // 3) Discord webhook URL。
    out = out.replace(
      /https:\/\/(discord|discordapp|canary\.discord|ptb\.discord)\.com\/api\/webhooks\/\S+/gi,
      '[REDACTED_WEBHOOK]',
    );

    // 4) Authorization: Bearer 形式を先に処理し、単独 Bearer はその後。
    out = out.replace(/Authorization\s*:\s*Bearer\s+\S+/gi, 'Authorization: Bearer [REDACTED]');
    out = out.replace(/\bBearer\s+\S+/gi, 'Bearer [REDACTED]');

    // 5) key=value / key:value 形式（引用符付きキー・値にも対応）。
    //    escaped JSON（\"password\":\"hunter2\" 等）でも、引用符の前の
    //    バックスラッシュを許容する（鍵・値とも）。
    out = out.replace(
      /(\\?["']?)(rcon\.password|password|passwd|pwd|secret[_-]?key|secret|token|api[_-]?key)(\\?["']?)\s*([=:])\s*(\\?"(?:[^"\\\n]|\\.)*\\?"|\\?'(?:[^'\\\n]|\\.)*\\?'|[^\s,}\]]+)/gi,
      (match, q1, key, q2, sep, val) => {
        let quoteOpen = '';
        let quoteClose = '';
        if (
          val.length >= 3 &&
          (val.startsWith('\\"') || val.startsWith("\\'"))
        ) {
          quoteOpen = val.slice(0, 2);
          quoteClose = val.endsWith(quoteOpen) ? quoteOpen : val[1];
        } else if (val.length >= 2 && (val[0] === '"' || val[0] === "'")) {
          quoteOpen = val[0];
          quoteClose = val[0];
        }
        const outSep = q1 || q2 ? sep : '=';
        return `${q1}${key}${q2}${outSep}${quoteOpen}[REDACTED]${quoteClose}`;
      },
    );

    // 6) sk- 形式の API キー。
    out = out.replace(/sk-[A-Za-z0-9_\-]{16,}/g, '[REDACTED_KEY]');

    return out;
  }

  function maskDeep(value, seen = new WeakSet()) {
    if (typeof value === 'string') {
      return mask(value);
    }
    if (Array.isArray(value)) {
      if (seen.has(value)) {
        return value;
      }
      seen.add(value);
      const out = value.map((item) => maskDeep(item, seen));
      seen.delete(value);
      return out;
    }
    if (value !== null && typeof value === 'object') {
      // Date 等の非プレーンオブジェクトはそのまま返す。
      const proto = Object.getPrototypeOf(value);
      if (proto !== Object.prototype && proto !== null) {
        return value;
      }
      if (seen.has(value)) {
        return value;
      }
      seen.add(value);
      const out = {};
      for (const [key, item] of Object.entries(value)) {
        out[mask(key)] = maskDeep(item, seen);
      }
      seen.delete(value);
      return out;
    }
    return value;
  }

  return { mask, maskDeep };
}

const defaultMasker = createMasker();

export function maskSecrets(text) {
  return defaultMasker.mask(text);
}
