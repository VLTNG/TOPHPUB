#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""TopHub desktop client (ChatGPT-like).
Multiple chats and API providers, personalization, memory, voice, dark/light themes,
share-link import. Run: python tophub_pc.py   |   Selftest: python tophub_pc.py --selftest
"""
import base64
import json
import mimetypes
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import uuid

APP_DIR = os.path.dirname(os.path.abspath(__file__))
LOGO_PATH = os.path.join(APP_DIR, "tophub_logo.png")
DB_PATH = os.path.join(APP_DIR, "tophub_chat.db")
CFG_PATH = os.path.join(APP_DIR, "tophub_config.json")
LEGACY_DB_PATH = os.path.join(APP_DIR, "deepseek_chat.db")
LEGACY_CFG_PATH = os.path.join(APP_DIR, "deepseek_config.json")


def migrate_legacy_files():
    """Переносит старые deepseek_chat.db/deepseek_config.json в tophub_* один раз."""
    try:
        if not os.path.exists(CFG_PATH) and os.path.exists(LEGACY_CFG_PATH):
            shutil.copyfile(LEGACY_CFG_PATH, CFG_PATH)
        if not os.path.exists(DB_PATH) and os.path.exists(LEGACY_DB_PATH):
            shutil.copyfile(LEGACY_DB_PATH, DB_PATH)
    except Exception:
        pass


migrate_legacy_files()

SHARE_API = "https://chat.deepseek.com/api/v0/share/content?share_id="
DEEPSEEK_MODELS = ["deepseek-flash", "deepseek-v4-pro"]
DEFAULT_MODEL = "deepseek-flash"
DEFAULT_BASE = "https://api.deepseek.com"
DEFAULT_SYSTEM = "Ты — дружелюбный помощник. Отвечай по-русски, понятно и по делу."
PRESETS = [20, 40, 100, 250, 500, 1000]
DISPLAY_LIMIT = 200
MAX_MEMORIES = 200
RATES = [0.8, 1.0, 1.2, 1.4]

STYLE_OPTS = ["По умолчанию", "Дружелюбный", "Профессиональный", "Прямой и краткий", "Тёплый и поддерживающий"]
FRIEND_OPTS = ["По умолчанию", "Сдержанная", "Дружелюбная", "Очень дружелюбная"]
ENTHUS_OPTS = ["По умолчанию", "Спокойный", "Умеренный", "Высокий"]
EMOJI_OPTS = ["По умолчанию", "Никогда", "Редко", "Иногда", "Часто"]
VISUAL_OPTS = ["По умолчанию", "Минимум", "Умеренно", "Максимум"]
LIST_OPTS = ["По умолчанию", "Минимум", "Умеренно", "Максимум"]

DEFAULT_CONFIG = {
    "api_key": "",
    "model": DEFAULT_MODEL,
    "context_limit": 500,
    "system_prompt": DEFAULT_SYSTEM,
    "memory_enabled": True,
    "auto_memory": True,
    "voice_reply": False,
    "theme": "dark",
    "providers": [],
    "active_provider_id": "",
    "p_style": "0",
    "p_friend": "0",
    "p_enthus": "0",
    "p_emoji": "0",
    "p_visual": "0",
    "p_lists": "0",
    "tts_voice": "",
    "tts_rate": 1.0,
}

# ---------- core ----------

def clamp_context(v):
    try:
        n = int(v)
    except Exception:
        n = 500
    if n < 2:
        n = 2
    if n > 2000:
        n = 2000
    return n


def split_models(value):
    if isinstance(value, list):
        raw = value
    else:
        raw = re.split(r"[,\n;]+", str(value or ""))
    out = []
    for m in raw:
        m = str(m).strip()
        if m and m not in out:
            out.append(m)
    return out


def _ensure_providers(cfg):
    ps = cfg.get("providers")
    if not isinstance(ps, list):
        ps = []
    clean = []
    for i, p in enumerate(ps):
        if not isinstance(p, dict):
            continue
        q = {
            "id": str(p.get("id") or ("p%d" % i)),
            "name": str(p.get("name") or "API"),
            "base": str(p.get("base") or DEFAULT_BASE).strip(),
            "key": str(p.get("key") or "").strip(),
            "models": split_models(p.get("models") or []),
        }
        if not q["models"]:
            q["models"] = list(DEEPSEEK_MODELS) if "deepseek" in q["name"].lower() else [DEFAULT_MODEL]
        clean.append(q)
    if not clean:
        clean = [{
            "id": "deepseek",
            "name": "DeepSeek",
            "base": DEFAULT_BASE,
            "key": str(cfg.get("api_key") or "").strip(),
            "models": list(DEEPSEEK_MODELS),
        }]
    cfg["providers"] = clean
    ids = [p["id"] for p in clean]
    if cfg.get("active_provider_id") not in ids:
        cfg["active_provider_id"] = ids[0]
    return cfg


def load_config():
    cfg = {k: (list(v) if isinstance(v, list) else v) for k, v in DEFAULT_CONFIG.items()}
    try:
        with open(CFG_PATH, "r", encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data, dict):
            for k in cfg:
                if k in data:
                    cfg[k] = data[k]
    except Exception:
        pass
    cfg["context_limit"] = clamp_context(cfg.get("context_limit", 500))
    if not str(cfg.get("model") or "").strip():
        cfg["model"] = DEFAULT_MODEL
    for k in ("memory_enabled", "auto_memory", "voice_reply"):
        cfg[k] = bool(cfg.get(k))
    if cfg.get("theme") not in ("dark", "light"):
        cfg["theme"] = "dark"
    try:
        r = float(cfg.get("tts_rate", 1.0))
    except Exception:
        r = 1.0
    cfg["tts_rate"] = min(2.0, max(0.5, r))
    for k in ("p_style", "p_friend", "p_enthus", "p_emoji", "p_visual", "p_lists"):
        cfg[k] = str(cfg.get(k, "0"))
    _ensure_providers(cfg)
    return cfg


def save_config(cfg):
    _ensure_providers(cfg)
    clean = {
        "api_key": str(cfg.get("api_key", "")).strip(),
        "model": str(cfg.get("model") or DEFAULT_MODEL).strip() or DEFAULT_MODEL,
        "context_limit": clamp_context(cfg.get("context_limit", 500)),
        "system_prompt": str(cfg.get("system_prompt", DEFAULT_SYSTEM)),
        "memory_enabled": bool(cfg.get("memory_enabled", True)),
        "auto_memory": bool(cfg.get("auto_memory", True)),
        "voice_reply": bool(cfg.get("voice_reply", False)),
        "theme": cfg.get("theme") if cfg.get("theme") in ("dark", "light") else "dark",
        "providers": cfg["providers"],
        "active_provider_id": cfg["active_provider_id"],
        "tts_voice": str(cfg.get("tts_voice", "")),
        "tts_rate": float(cfg.get("tts_rate", 1.0)),
    }
    for k in ("p_style", "p_friend", "p_enthus", "p_emoji", "p_visual", "p_lists"):
        clean[k] = str(cfg.get(k, "0"))
    with open(CFG_PATH, "w", encoding="utf-8") as f:
        json.dump(clean, f, ensure_ascii=False, indent=2)
    return clean


def active_provider(cfg):
    _ensure_providers(cfg)
    aid = cfg.get("active_provider_id")
    for p in cfg["providers"]:
        if p["id"] == aid:
            return p
    return cfg["providers"][0]


def all_model_entries(cfg):
    _ensure_providers(cfg)
    out = []
    aid = cfg.get("active_provider_id")
    for p in cfg["providers"]:
        for m in p["models"]:
            out.append((p, m, (p["id"] == aid), "%s%s · %s" % ("★ " if p["id"] == aid else "   ", p["name"], m)))
    cur = cfg.get("model") or DEFAULT_MODEL
    if not any(p["id"] == aid and m == cur for p, m, _, _ in out):
        ap = active_provider(cfg)
        out.insert(0, (ap, cur, True, "★ %s · %s" % (ap["name"], cur)))
    return out


def provider_for_model(cfg, model):
    _ensure_providers(cfg)
    for p in cfg["providers"]:
        if model in p["models"] and p["key"].strip():
            return p
    return active_provider(cfg)


def balance_url(provider):
    low = str((provider or {}).get("base") or "").lower()
    if "api.deepseek.com" in low:
        return "https://api.deepseek.com/user/balance"
    if "openrouter.ai" in low:
        return "https://openrouter.ai/api/v1/credits"
    return None


def fetch_balance(provider):
    key = str((provider or {}).get("key") or "").strip()
    if not key:
        raise RuntimeError("ключ не задан")
    url = balance_url(provider)
    if not url:
        raise RuntimeError("нет данных для этого API")
    req = urllib.request.Request(
        url, method="GET",
        headers={"Accept": "application/json", "Authorization": "Bearer " + key},
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            data = json.loads(r.read().decode("utf-8", errors="replace"))
    except urllib.error.HTTPError as e:
        if e.code == 401:
            raise RuntimeError("ошибка ключа")
        raise RuntimeError("HTTP %s" % e.code)
    except Exception as e:
        raise RuntimeError("нет связи: %s" % e)
    if "openrouter" in url:
        d = data.get("data") or {}
        try:
            total = float(d.get("total_credits") or 0)
            usage = float(d.get("total_usage") or 0)
        except Exception:
            total = usage = 0.0
        return "$%.2f" % max(0.0, total - usage)
    infos = data.get("balance_infos") or []
    nonzero, zero = [], None
    for bi in infos:
        if not isinstance(bi, dict):
            continue
        tb = str(bi.get("total_balance") or "").strip()
        cur = str(bi.get("currency") or "").strip()
        if not tb:
            continue
        part = (tb + " " + cur).strip()
        try:
            val = float(tb)
        except Exception:
            val = 0.0
        if val > 0:
            nonzero.append(part)
        elif zero is None:
            zero = part
    if nonzero:
        return " · ".join(nonzero)
    if zero:
        return zero
    raise RuntimeError("нет данных о балансе")


def chat_endpoint(base):
    b = str(base or DEFAULT_BASE).strip()
    while b.endswith("/"):
        b = b[:-1]
    if b.endswith("/chat/completions"):
        return b
    return b + "/chat/completions"


def extract_share_id(link):
    if not link:
        return None
    s = str(link).strip()
    m = re.search(r"/share/([A-Za-z0-9_-]+)", s)
    if m:
        return m.group(1)
    m = re.search(r"[?&]share_id=([A-Za-z0-9_-]+)", s)
    if m:
        return m.group(1)
    if re.fullmatch(r"[A-Za-z0-9_-]{6,64}", s):
        return s
    return None


def parse_share_payload(data):
    biz = None
    if isinstance(data, dict):
        d = data.get("data")
        if isinstance(d, dict):
            biz = d.get("biz_data")
    msgs = biz.get("messages") if isinstance(biz, dict) else None
    if not isinstance(msgs, list):
        raise ValueError("В ответе нет сообщений чата")
    out = []
    for m in msgs:
        if not isinstance(m, dict):
            continue
        role = str(m.get("role", "")).lower()
        if "user" in role:
            db_role = "user"
        elif "assistant" in role:
            db_role = "assistant"
        else:
            continue
        frags = m.get("fragments")
        if not isinstance(frags, list):
            continue
        parts = []
        for f in frags:
            if not isinstance(f, dict):
                continue
            if f.get("type") in ("REQUEST", "RESPONSE"):
                c = f.get("content") or ""
                if c:
                    parts.append(c)
        if parts:
            out.append((db_role, "\n\n".join(parts)))
    return out


def fetch_share(share_id):
    req = urllib.request.Request(
        SHARE_API + share_id,
        headers={
            "Accept": "application/json",
            "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                          "(KHTML, like Gecko) Chrome/120.0 Safari/537.36",
        },
    )
    with urllib.request.urlopen(req, timeout=120) as r:
        raw = r.read().decode("utf-8", errors="replace")
    return parse_share_payload(json.loads(raw))


def make_title(text):
    t = re.sub(r"\s+", " ", str(text or "")).strip()
    if not t:
        return "Новый чат"
    return t if len(t) <= 38 else t[:38] + "…"


def is_deepseek_provider(provider):
    return "api.deepseek.com" in str((provider or {}).get("base") or "").lower()


def files_endpoint(provider):
    b = str((provider or {}).get("base") or DEFAULT_BASE).strip()
    while b.endswith("/"):
        b = b[:-1]
    if b.endswith("/chat/completions"):
        b = b[:-len("/chat/completions")]
    if b.endswith("/v1"):
        b = b[:-3]
    return b + "/files"


def upload_file(provider, data, filename, mime, purpose):
    key = str((provider or {}).get("key") or "").strip()
    if not key:
        raise RuntimeError("ключ не задан")
    boundary = "----DeepSeekClient" + uuid.uuid4().hex
    safe = str(filename or "file").replace('"', "_").replace("\r", "").replace("\n", "")
    body = b"".join([
        ("--" + boundary + "\r\n").encode(),
        b'Content-Disposition: form-data; name="purpose"\r\n\r\n',
        str(purpose).encode("utf-8"),
        ("\r\n--" + boundary + "\r\n").encode(),
        ('Content-Disposition: form-data; name="file"; filename="' + safe + '"\r\n').encode("utf-8"),
        ("Content-Type: " + str(mime or "application/octet-stream") + "\r\n\r\n").encode("utf-8"),
        data,
        ("\r\n--" + boundary + "--\r\n").encode(),
    ])
    req = urllib.request.Request(
        files_endpoint(provider), data=body, method="POST",
        headers={
            "Content-Type": "multipart/form-data; boundary=" + boundary,
            "Authorization": "Bearer " + key,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=180) as r:
            raw = r.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as e:
        detail = "HTTP %s" % e.code
        try:
            err = json.loads(e.read().decode("utf-8", errors="replace"))
            msg = (err.get("error") or {}).get("message") or err.get("message")
            if msg:
                detail += ": " + str(msg)
        except Exception:
            pass
        raise RuntimeError("загрузка файла: " + detail)
    except urllib.error.URLError as e:
        raise RuntimeError("загрузка файла: сеть недоступна: %s" % e.reason)
    o = json.loads(raw)
    fid = str(o.get("id") or "").strip()
    if not fid:
        raise RuntimeError("загрузка файла: сервер не вернул file_id")
    return fid


def build_chat_messages(system_prompt, messages):
    arr = []
    if system_prompt and system_prompt.strip():
        arr.append({"role": "system", "content": system_prompt})
    for item in messages:
        role, content = item[0], item[1]
        attachment = item[2] if len(item) > 2 else ""
        if role not in ("user", "assistant"):
            continue
        if role == "user" and attachment:
            blocks = [{"type": "text", "text": content}]
            if str(attachment).startswith("data:"):
                blocks.append({"type": "image_url", "image_url": {"url": attachment}})
            else:
                blocks.append({"type": "file", "file_id": attachment})
            arr.append({"role": role, "content": blocks})
        else:
            arr.append({"role": role, "content": content})
    return arr


def call_chat(provider, model, system_prompt, messages, timeout=180, max_tokens=4096):
    arr = build_chat_messages(system_prompt, messages)
    body = json.dumps({
        "model": model,
        "messages": arr,
        "stream": False,
        "max_tokens": max_tokens,
    }, ensure_ascii=False).encode("utf-8")
    key = str(provider.get("key") or "").strip()
    req = urllib.request.Request(
        chat_endpoint(provider.get("base")),
        data=body,
        method="POST",
        headers={
            "Content-Type": "application/json; charset=utf-8",
            "Authorization": "Bearer " + key,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            raw = r.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as e:
        detail = "HTTP %s" % e.code
        try:
            err = json.loads(e.read().decode("utf-8", errors="replace"))
            msg = (err.get("error") or {}).get("message")
            if msg:
                detail += ": " + str(msg)
        except Exception:
            pass
        if e.code == 401:
            detail += " (неверный API-ключ)"
        elif e.code == 402:
            detail += " (недостаточно средств на балансе)"
        elif e.code == 429:
            detail += " (слишком много запросов, попробуй позже)"
        raise RuntimeError(detail)
    except urllib.error.URLError as e:
        raise RuntimeError("сеть недоступна: %s" % e.reason)
    data = json.loads(raw)
    choices = data.get("choices") or []
    if not choices:
        raise RuntimeError("Пустой ответ от API")
    msg = choices[0].get("message") or {}
    answer = (msg.get("content") or "").strip()
    if not answer:
        answer = (msg.get("reasoning_content") or "").strip()
    if not answer:
        raise RuntimeError("Пустой ответ от API")
    usage = data.get("usage") or {}
    total = int(usage.get("total_tokens") or 0)
    return answer, total


class ChatDb:
    def __init__(self, path=DB_PATH):
        self.path = path
        self.init()

    def conn(self):
        return sqlite3.connect(self.path)

    def init(self):
        c = self.conn()
        try:
            c.execute(
                "CREATE TABLE IF NOT EXISTS messages("
                "_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                "role TEXT NOT NULL, content TEXT NOT NULL, "
                "attachment TEXT NOT NULL DEFAULT '', "
                "tokens INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)"
            )
            c.execute(
                "CREATE TABLE IF NOT EXISTS chats("
                "_id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, "
                "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)"
            )
            c.execute(
                "CREATE TABLE IF NOT EXISTS memories("
                "_id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created_at INTEGER NOT NULL)"
            )
            cols = [r[1] for r in c.execute("PRAGMA table_info(messages)").fetchall()]
            if "chat_id" not in cols:
                c.execute("ALTER TABLE messages ADD COLUMN chat_id INTEGER NOT NULL DEFAULT 0")
            if "attachment" not in cols:
                c.execute("ALTER TABLE messages ADD COLUMN attachment TEXT NOT NULL DEFAULT ''")
            c.commit()
            n = c.execute("SELECT COUNT(*) FROM messages WHERE chat_id=0").fetchone()[0]
            if n > 0:
                cnt_chats = c.execute("SELECT COUNT(*) FROM chats").fetchone()[0]
                if cnt_chats == 0:
                    now = int(time.time() * 1000)
                    cur = c.execute(
                        "INSERT INTO chats(title, created_at, updated_at) VALUES(?,?,?)",
                        ("История", now, now),
                    )
                    cid = cur.lastrowid
                    c.execute("UPDATE messages SET chat_id=? WHERE chat_id=0", (cid,))
                    c.commit()
        finally:
            c.close()

    def chats(self):
        c = self.conn()
        try:
            return c.execute("SELECT _id, title FROM chats ORDER BY updated_at DESC").fetchall()
        finally:
            c.close()

    def chat(self, chat_id):
        c = self.conn()
        try:
            return c.execute("SELECT _id, title FROM chats WHERE _id=?", (chat_id,)).fetchone()
        finally:
            c.close()

    def create_chat(self, title="Новый чат"):
        now = int(time.time() * 1000)
        c = self.conn()
        try:
            cur = c.execute("INSERT INTO chats(title, created_at, updated_at) VALUES(?,?,?)", (title, now, now))
            c.commit()
            return cur.lastrowid
        finally:
            c.close()

    def touch_chat(self, chat_id, title=None):
        c = self.conn()
        try:
            now = int(time.time() * 1000)
            if title is not None:
                c.execute("UPDATE chats SET updated_at=?, title=? WHERE _id=?", (now, title, chat_id))
            else:
                c.execute("UPDATE chats SET updated_at=? WHERE _id=?", (now, chat_id))
            c.commit()
        finally:
            c.close()

    def delete_chat(self, chat_id):
        c = self.conn()
        try:
            c.execute("DELETE FROM messages WHERE chat_id=?", (chat_id,))
            c.execute("DELETE FROM chats WHERE _id=?", (chat_id,))
            c.commit()
        finally:
            c.close()

    def add(self, chat_id, role, content, tokens=0):
        with self.conn() as c:
            cur = c.execute(
                "INSERT INTO messages(chat_id, role, content, tokens, created_at) VALUES(?,?,?,?,?)",
                (chat_id, role, content, int(tokens), int(time.time() * 1000)),
            )
            mid = cur.lastrowid
        self.touch_chat(chat_id)
        return mid

    def set_attachment(self, msg_id, file_id):
        with self.conn() as c:
            c.execute("UPDATE messages SET attachment=? WHERE _id=?", (str(file_id or ""), int(msg_id)))

    def add_many(self, chat_id, items):
        c = self.conn()
        try:
            now = int(time.time() * 1000)
            c.executemany(
                "INSERT INTO messages(chat_id, role, content, tokens, created_at) VALUES(?,?,?,?,?)",
                [(chat_id, r, t, 0, now) for r, t in items],
            )
            c.execute("UPDATE chats SET updated_at=? WHERE _id=?", (now, chat_id))
            c.commit()
        finally:
            c.close()
        return len(items)

    def delete_message(self, msg_id):
        with self.conn() as c:
            c.execute("DELETE FROM messages WHERE _id=?", (msg_id,))

    def last(self, chat_id, limit):
        if not chat_id:
            return []
        c = self.conn()
        try:
            rows = c.execute(
                "SELECT _id, role, content, tokens, attachment FROM messages WHERE chat_id=? "
                "ORDER BY _id DESC LIMIT ?", (int(chat_id), int(limit)),
            ).fetchall()
        finally:
            c.close()
        rows.reverse()
        return rows

    def count(self, chat_id):
        if not chat_id:
            return 0
        c = self.conn()
        try:
            return c.execute("SELECT COUNT(*) FROM messages WHERE chat_id=?", (chat_id,)).fetchone()[0]
        finally:
            c.close()

    def total_tokens(self):
        c = self.conn()
        try:
            return c.execute("SELECT COALESCE(SUM(tokens),0) FROM messages").fetchone()[0]
        finally:
            c.close()

    def clear_all_chats(self):
        c = self.conn()
        try:
            c.execute("DELETE FROM messages")
            c.execute("DELETE FROM chats")
            c.commit()
            c.execute("VACUUM")
        except Exception:
            pass
        finally:
            c.close()

    def memories(self):
        c = self.conn()
        try:
            return c.execute("SELECT _id, text FROM memories ORDER BY _id DESC").fetchall()
        finally:
            c.close()

    def add_memory(self, text):
        t = re.sub(r"\s+", " ", str(text or "")).strip()
        if len(t) < 2:
            return 0
        if len(t) > 400:
            t = t[:400]
        for _, existing in self.memories():
            if existing.strip().lower() == t.lower():
                return 0
        with self.conn() as c:
            cur = c.execute("INSERT INTO memories(text, created_at) VALUES(?,?)", (t, int(time.time() * 1000)))
            return cur.lastrowid

    def delete_memory(self, mem_id):
        with self.conn() as c:
            c.execute("DELETE FROM memories WHERE _id=?", (mem_id,))

    def clear_memories(self):
        with self.conn() as c:
            c.execute("DELETE FROM memories")


def personalization_prompt(cfg):
    parts = []
    def pick(key, mapping):
        try:
            idx = int(str(cfg.get(key, "0")))
        except Exception:
            idx = 0
        if 1 <= idx < len(mapping):
            parts.append(mapping[idx])
    pick("p_style", ["", "Стиль и тон ответов: дружелюбный.", "Стиль и тон ответов: профессиональный.", "Стиль и тон ответов: прямой и краткий.", "Стиль и тон ответов: тёплый и поддерживающий."])
    pick("p_friend", ["", "Дружелюбие: сдержанно.", "Дружелюбие: дружелюбно.", "Дружелюбие: очень дружелюбно."])
    pick("p_enthus", ["", "Энтузиазм: спокойно.", "Энтузиазм: умеренно.", "Энтузиазм: с воодушевлением."])
    pick("p_emoji", ["", "Никогда не используй эмодзи.", "Используй эмодзи редко.", "Используй эмодзи иногда.", "Используй эмодзи часто."])
    pick("p_visual", ["", "Минимум визуальных элементов: только текст.", "Умеренно используй визуальные элементы и таблицы.", "Максимум визуального и интерактивного контента."])
    pick("p_lists", ["", "Минимум заголовков и списков, отвечай связным текстом.", "Умеренно используй заголовки и списки.", "Широко используй заголовки и списки."])
    return " ".join(parts).strip()


def build_system_prompt(cfg, db):
    parts = []
    instr = str(cfg.get("system_prompt") or "").strip()
    if instr:
        parts.append(instr)
    pers = personalization_prompt(cfg)
    if pers:
        parts.append("Настройки стиля ответов: " + pers)
    if cfg.get("memory_enabled", True):
        mems = db.memories()
        if mems:
            lines = ["Сохранённые воспоминания о пользователе (используй их естественно, не перечисляй списком):"]
            for _, text in mems:
                lines.append("- " + text)
            parts.append("\n".join(lines))
    return "\n\n".join(parts)


def extract_memories(cfg, db, user_text, assistant_text):
    if not (cfg.get("memory_enabled", True) and cfg.get("auto_memory", True)):
        return 0
    existing = db.memories()
    if len(existing) >= MAX_MEMORIES:
        return 0
    ex = "\n".join("- " + t for _, t in existing) or "(пусто)"
    prompt = (
        "Ты извлекаешь долговременные факты о пользователе из диалога для функции памяти. "
        "Верни ТОЛЬКО JSON-массив строк без пояснений. Запоминай только устойчивые предпочтения, "
        "важные факты, имена, проекты, привычки. Не записывай мелочи, разовые просьбы и то, что уже "
        "есть в списке. Если нового важного нет, верни [].\n\n"
        "Уже сохранено:\n" + ex + "\n\nНовый диалог:\nПользователь: " +
        str(user_text)[:3000] + "\nАссистент: " + str(assistant_text)[:3000]
    )
    _ensure_providers(cfg)
    prov = None
    model = DEFAULT_MODEL
    for p in cfg["providers"]:
        if DEFAULT_MODEL in p["models"] and p.get("key", "").strip():
            prov = p
            break
    if prov is None:
        prov = provider_for_model(cfg, cfg.get("model") or DEFAULT_MODEL)
        model = (prov.get("models") or [DEFAULT_MODEL])[0]
    answer, _ = call_chat(prov, model, "", [("user", prompt)], max_tokens=500)
    a = answer.find("[")
    b = answer.rfind("]")
    if a < 0 or b <= a:
        return 0
    try:
        items = json.loads(answer[a:b + 1])
    except Exception:
        return 0
    if not isinstance(items, list):
        return 0
    added = 0
    for fact in items:
        if added >= 3 or len(db.memories()) >= MAX_MEMORIES:
            break
        if not isinstance(fact, str):
            continue
        fact = fact.strip()
        if len(fact) < 3 or len(fact) > 300:
            continue
        if db.add_memory(fact):
            added += 1
    return added


_VOICE_PROC = None

def list_windows_voices():
    if os.name != "nt":
        return []
    try:
        script = (
            "[Console]::OutputEncoding=[Text.Encoding]::UTF8; "
            "Add-Type -AssemblyName System.Speech; "
            "$s=New-Object System.Speech.Synthesis.SpeechSynthesizer; "
            "$s.GetInstalledVoices() | ForEach-Object { $_.VoiceInfo.Name + '|' + $_.VoiceInfo.Culture.Name }"
        )
        r = subprocess.run(["powershell", "-NoProfile", "-Command", script],
                           capture_output=True, timeout=12)
        out = (r.stdout or b"").decode("utf-8", errors="replace")
        res = []
        for line in out.splitlines():
            line = line.strip()
            if "|" in line:
                name, culture = line.rsplit("|", 1)
                res.append((name.strip(), culture.strip()))
        return res
    except Exception:
        return []


def speak_windows(text, voice="", rate=1.0):
    global _VOICE_PROC
    if os.name != "nt":
        return
    try:
        if _VOICE_PROC is not None and _VOICE_PROC.poll() is None:
            try:
                _VOICE_PROC.terminate()
            except Exception:
                pass
        b64 = base64.b64encode(str(text).encode("utf-16le")).decode("ascii")
        try:
            r = int(round((float(rate) - 1.0) * 10))
        except Exception:
            r = 0
        r = max(-10, min(10, r))
        safe_voice = str(voice or "").replace("'", "''")
        select = ""
        if safe_voice:
            select = "try { $s.SelectVoice('%s') } catch {}; " % safe_voice
        else:
            select = "try { $ru=$s.GetInstalledVoices() | Where-Object { $_.VoiceInfo.Culture.Name -like 'ru*' } | Select-Object -First 1; if($ru){ $s.SelectVoice($ru.VoiceInfo.Name) } } catch {}; "
        script = (
            "[Console]::OutputEncoding=[Text.Encoding]::UTF8; "
            "Add-Type -AssemblyName System.Speech; "
            "$s=New-Object System.Speech.Synthesis.SpeechSynthesizer; " + select +
            "$s.Rate=%d; " % r +
            "$t=[Text.Encoding]::Unicode.GetString([Convert]::FromBase64String('%s')); " % b64 +
            "$s.Speak($t)"
        )
        _VOICE_PROC = subprocess.Popen(["powershell", "-NoProfile", "-Command", script],
                                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except Exception:
        pass


# ---------- selftest ----------

def selftest():
    assert extract_share_id("https://chat.deepseek.com/share/s6x9ev9p2uglaaam5k") == "s6x9ev9p2uglaaam5k"
    assert extract_share_id("https://chat.deepseek.com/share/s6x9ev9p2uglaaam5k?x=1") == "s6x9ev9p2uglaaam5k"
    assert extract_share_id("s6x9ev9p2uglaaam5k") == "s6x9ev9p2uglaaam5k"
    assert extract_share_id("not a link") is None
    assert clamp_context(0) == 2 and clamp_context(5000) == 2000 and clamp_context("abc") == 500
    assert make_title("привет   мир") == "привет мир"
    assert chat_endpoint("https://api.deepseek.com") == "https://api.deepseek.com/chat/completions"
    assert chat_endpoint("https://api.openai.com/v1/") == "https://api.openai.com/v1/chat/completions"
    assert chat_endpoint("https://x/v1/chat/completions") == "https://x/v1/chat/completions"
    assert balance_url({"base": "https://api.deepseek.com"}) == "https://api.deepseek.com/user/balance"
    assert balance_url({"base": "https://openrouter.ai/api/v1"}) == "https://openrouter.ai/api/v1/credits"
    assert balance_url({"base": "https://api.openai.com/v1"}) is None
    assert files_endpoint({"base": "https://api.deepseek.com"}) == "https://api.deepseek.com/files"
    assert files_endpoint({"base": "https://api.deepseek.com/v1"}) == "https://api.deepseek.com/files"
    ms = build_chat_messages("sys", [("user", "смотри", "file-api-123"), ("assistant", "ок", "")])
    assert ms[1]["content"][1] == {"type": "file", "file_id": "file-api-123"}, ms
    ms2 = build_chat_messages("", [("user", "что тут", "data:image/jpeg;base64,AAA")])
    assert ms2[0]["content"][1]["type"] == "image_url", ms2
    cfg = {k: (list(v) if isinstance(v, list) else v) for k, v in DEFAULT_CONFIG.items()}
    cfg["api_key"] = "legacy"
    cfg["p_emoji"] = "1"
    _ensure_providers(cfg)
    assert cfg["providers"][0]["key"] == "legacy" and len(cfg["providers"]) == 1
    assert "эмодзи" in personalization_prompt(cfg).lower()
    assert "Стиль" not in personalization_prompt({"p_style": "0"})
    sample = {"data": {"biz_data": {"messages": [
        {"role": "USER", "fragments": [{"type": "REQUEST", "content": "привет"}]},
        {"role": "ASSISTANT", "fragments": [
            {"type": "THINK", "content": "скрытое"},
            {"type": "TOOL_SEARCH", "content": "поиск"},
            {"type": "RESPONSE", "content": "привет!"}]},
        {"role": "ASSISTANT", "fragments": [{"type": "THINK", "content": "только мысли"}]},
    ]}}}
    parsed = parse_share_payload(sample)
    assert parsed == [("user", "привет"), ("assistant", "привет!")], parsed

    p = os.path.join(tempfile.mkdtemp(), "t.db")
    db = ChatDb(p)
    c1 = db.create_chat("Чат 1")
    c2 = db.create_chat("Чат 2")
    db.add(c1, "user", "a")
    db.add(c1, "assistant", "b", 123)
    db.add(c2, "user", "c")
    assert db.count(c1) == 2 and db.count(c2) == 1
    assert [r[2] for r in db.last(c1, 10)] == ["a", "b"]
    assert [r[2] for r in db.last(c2, 10)] == ["c"]
    assert db.total_tokens() == 123
    assert db.add_memory("Любит краткость") > 0
    assert db.add_memory("Любит краткость") == 0
    assert len(db.memories()) == 1
    db.delete_chat(c1)
    assert db.count(c1) == 0 and len(db.chats()) == 1
    db.clear_memories()
    assert db.memories() == []
    db.clear_all_chats()
    assert db.chats() == []
    p2 = os.path.join(tempfile.mkdtemp(), "old.db")
    raw = sqlite3.connect(p2)
    raw.execute("CREATE TABLE messages(_id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT NOT NULL, content TEXT NOT NULL, tokens INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)")
    raw.execute("INSERT INTO messages(role, content, created_at) VALUES('user','old',1)")
    raw.commit()
    raw.close()
    db2 = ChatDb(p2)
    chats = db2.chats()
    assert len(chats) == 1, chats
    assert db2.count(chats[0][0]) == 1
    print("selftest OK")


# ---------- GUI ----------

try:
    import tkinter as tk
    from tkinter import font as tkfont, messagebox, simpledialog
    HAS_TK = True
except Exception:
    HAS_TK = False

if not HAS_TK:
    class _DummyTk:
        class Tk:
            pass
    tk = _DummyTk()
    messagebox = simpledialog = None

DARK = {
    "bg": "#212121", "sidebar": "#171717", "panel": "#2F2F2F", "strip": "#171717",
    "accent": "#10A37F", "text": "#ECECEC", "muted": "#A5A5A5", "border": "#3D3D3D",
    "red": "#F87171", "send_bg": "#FFFFFF", "send_fg": "#000000", "hint": "#8E8E8E",
    "user": "#2F2F2F", "select": "#2F2F2F",
}
LIGHT = {
    "bg": "#FFFFFF", "sidebar": "#F9F9F9", "panel": "#F4F4F4", "strip": "#F9F9F9",
    "accent": "#10A37F", "text": "#0D0D0D", "muted": "#6E6E6E", "border": "#E5E5E5",
    "red": "#DC2626", "send_bg": "#0D0D0D", "send_fg": "#FFFFFF", "hint": "#8E8E8E",
    "user": "#F4F4F4", "select": "#E9E9E9",
}


def run_gui():
    if not HAS_TK:
        print("tkinter не установлен — запусти в обычном Python с Tk (Windows-сборка).")
        return
    cfg = load_config()
    db = ChatDb()
    app = App(cfg, db)
    app.mainloop()


class App(tk.Tk):
    def __init__(self, cfg, db):
        super().__init__()
        self.cfg = cfg
        self.db = db
        self.pal = DARK if cfg.get("theme") == "dark" else LIGHT
        self.current_chat_id = 0
        self.sending = False
        self.sidebar_visible = True
        self.welcome_frame = None
        self.voices_cache = None
        self.balance = {}
        self._api_refresh = None
        self.title("TopHub — by vltng")
        self.geometry("1040x720")
        self.minsize(760, 520)
        self.configure(bg=self.pal["bg"])
        self._build()
        self.apply_theme()
        chats = self.db.chats()
        if chats:
            self.current_chat_id = chats[0][0]
        self.load_history()
        self.refresh_sidebar()
        self.update_status()
        self.refresh_balances()
        self.after(300, self._first_run_check)

    def refresh_balances(self):
        for q in self.cfg.get("providers", []):
            if not q.get("key", "").strip():
                continue
            def work(prov=q):
                try:
                    txt = fetch_balance(prov)
                except Exception as e:
                    txt = "— (" + str(e) + ")"
                self.after(0, lambda pid=prov["id"], t=txt: self._on_balance(pid, t))
            threading.Thread(target=work, daemon=True).start()

    def _on_balance(self, pid, text):
        self.balance[pid] = text
        self.update_status()
        if self._api_refresh is not None:
            try:
                self._api_refresh()
            except Exception:
                self._api_refresh = None

    def color(self, k):
        return self.pal[k]

    # ---------- build ----------
    def _build(self):
        self.container = tk.Frame(self, bg=self.pal["bg"])
        self.container.pack(fill="both", expand=True)

        self.sidebar = tk.Frame(self.container, width=270, bg=self.pal["sidebar"])
        self.sidebar.pack(side="left", fill="y")
        self.sidebar.pack_propagate(False)

        self.brand_frame = tk.Frame(self.sidebar, bg=self.pal["sidebar"])
        self.brand_frame.pack(fill="x", padx=16, pady=(16, 8))
        self.logo32 = None
        try:
            if os.path.exists(LOGO_PATH):
                base_logo = tk.PhotoImage(file=LOGO_PATH)
                self.logo64 = base_logo
                self.logo32 = base_logo.subsample(2, 2)
                self.iconphoto(True, self.logo32)
        except Exception:
            self.logo32 = None
        self.brand_img = tk.Label(self.brand_frame, bg=self.pal["sidebar"], bd=0)
        if self.logo32 is not None:
            self.brand_img.configure(image=self.logo32)
            self.brand_img.pack(side="left", padx=(0, 8))
        self.brand = tk.Label(self.brand_frame, text="TopHub", font=("Segoe UI", 17, "bold"), anchor="w")
        self.brand.pack(side="left")

        self.new_chat_btn = tk.Button(self.sidebar, text="✎   Новый чат", anchor="w", relief="flat",
                                      bd=0, cursor="hand2", font=("Segoe UI", 11),
                                      command=self.new_chat)
        self.new_chat_btn.pack(fill="x", padx=10, pady=2, ipady=8)

        self.chats_label = tk.Label(self.sidebar, text="Чаты", font=("Segoe UI", 9), anchor="w")
        self.chats_label.pack(fill="x", padx=16, pady=(14, 4))

        self.chats_wrap = tk.Frame(self.sidebar, bg=self.pal["sidebar"])
        self.chats_wrap.pack(fill="both", expand=True, padx=8, pady=2)
        self.chat_list = tk.Listbox(self.chats_wrap, activestyle="none", relief="flat", bd=0,
                                    highlightthickness=0, font=("Segoe UI", 11),
                                    exportselection=False)
        self.side_scroll = tk.Scrollbar(self.chats_wrap, command=self.chat_list.yview)
        self.chat_list.configure(yscrollcommand=self.side_scroll.set)
        self.chat_list.pack(side="left", fill="both", expand=True)
        self.side_scroll.pack(side="right", fill="y")
        self.chat_list.bind("<<ListboxSelect>>", self._on_chat_select)
        self.chat_list.bind("<Button-3>", self._chat_context_menu)

        self.footer = tk.Frame(self.sidebar, bg=self.pal["sidebar"])
        self.footer.pack(fill="x", side="bottom", padx=10, pady=(4, 8))
        self.status_lbl = tk.Label(self.footer, text="", anchor="w", font=("Segoe UI", 8), justify="left")
        self.status_lbl.pack(fill="x", pady=(0, 4))
        self.mem_btn = tk.Button(self.footer, text="Воспоминания", anchor="w", relief="flat", bd=0,
                                 cursor="hand2", font=("Segoe UI", 10),
                                 command=self.open_memory_window)
        self.mem_btn.pack(fill="x", ipady=5)
        self.settings_btn = tk.Button(self.footer, text="⚙  Настройки", anchor="w", relief="flat", bd=0,
                                      cursor="hand2", font=("Segoe UI", 10),
                                      command=self.open_settings)
        self.settings_btn.pack(fill="x", ipady=5)
        self.credit = tk.Label(self.footer, text="by vltng", anchor="e", font=("Segoe UI", 7))
        self.credit.pack(fill="x")

        self.main = tk.Frame(self.container, bg=self.pal["bg"])
        self.main.pack(side="left", fill="both", expand=True)

        self.header = tk.Frame(self.main, bg=self.pal["bg"])
        self.header.pack(fill="x", padx=8, pady=(8, 4))
        self.menu_btn = tk.Button(self.header, text="☰", relief="flat", bd=0, cursor="hand2",
                                  font=("Segoe UI", 15), command=self.toggle_sidebar, width=3)
        self.menu_btn.pack(side="left")
        self.model_btn = tk.Button(self.header, text="", relief="flat", bd=0, cursor="hand2",
                                   font=("Segoe UI", 12, "bold"), command=self.show_model_menu)
        self.model_btn.pack(side="left", expand=True)
        self.header_new_btn = tk.Button(self.header, text="＋", relief="flat", bd=0, cursor="hand2",
                                        font=("Segoe UI", 15), command=self.new_chat, width=3)
        self.header_new_btn.pack(side="right")

        self.chat_wrap = tk.Frame(self.main, bg=self.pal["bg"])
        self.chat_wrap.pack(fill="both", expand=True, padx=10)
        self.chat_text = tk.Text(self.chat_wrap, wrap="word", relief="flat", bd=0,
                                 highlightthickness=0, padx=10, pady=10, cursor="arrow",
                                 font=("Segoe UI", 11), spacing1=2, spacing3=4)
        self.chat_scroll = tk.Scrollbar(self.chat_wrap, command=self.chat_text.yview)
        self.chat_text.configure(yscrollcommand=self.chat_scroll.set)
        self.chat_text.bind("<Button-1>", lambda e: "break")

        self.input_area = tk.Frame(self.main, bg=self.pal["bg"])
        self.input_area.pack(fill="x", padx=14, pady=(4, 2))
        self.attach_chip = tk.Label(self.input_area, text="", anchor="w", font=("Segoe UI", 9),
                                    cursor="hand2")
        self.attach_chip.bind("<Button-1>", lambda e: self.clear_attachment())
        self.attach_chip.pack(fill="x", pady=(0, 2))
        self.attach_chip.pack_forget()
        self.pill = tk.Frame(self.input_area, bg=self.pal["panel"], highlightthickness=1,
                             highlightbackground=self.pal["border"], bd=0)
        self.pill.pack(fill="x")
        self.attach_btn = tk.Button(self.pill, text="📎", relief="flat", bd=0, cursor="hand2",
                                    font=("Segoe UI", 13), command=self.pick_attachment, width=2)
        self.attach_btn.pack(side="left", padx=(4, 0), pady=6)
        self.input_text = tk.Text(self.pill, height=2, wrap="word", relief="flat", bd=0,
                                  highlightthickness=0, font=("Segoe UI", 11), padx=8, pady=10)
        self.input_text.pack(side="left", fill="x", expand=True)
        self.send_btn = tk.Button(self.pill, text="↑", relief="flat", bd=0, cursor="hand2",
                                  font=("Segoe UI", 15, "bold"), width=3, command=self.send_message)
        self.send_btn.pack(side="right", padx=6, pady=6, ipady=4)
        self.input_text.bind("<Return>", self._on_return)
        self.input_text.bind("<Shift-Return>", self._on_shift_return)
        self.input_text.bind("<KeyRelease>", lambda e: self._update_send_state())

        self.bottom_credit = tk.Label(self.main, text="by vltng", anchor="e", font=("Segoe UI", 7))
        self.bottom_credit.pack(fill="x", padx=14, pady=(0, 4))
        self.pending_attachment = None

    def _first_run_check(self):
        prov = active_provider(self.cfg)
        if not prov.get("key", "").strip():
            self.open_api_window()

    # ---------- theme ----------
    def apply_theme(self):
        self.pal = DARK if self.cfg.get("theme") == "dark" else LIGHT
        p = self.pal
        self.configure(bg=p["bg"])
        self.container.configure(bg=p["bg"])
        self.sidebar.configure(bg=p["sidebar"])
        self.brand_frame.configure(bg=p["sidebar"])
        self.brand_img.configure(bg=p["sidebar"])
        self.brand.configure(bg=p["sidebar"], fg=p["text"])
        self.new_chat_btn.configure(bg=p["sidebar"], fg=p["text"], activebackground=p["panel"], activeforeground=p["text"])
        self.chats_label.configure(bg=p["sidebar"], fg=p["muted"])
        self.chats_wrap.configure(bg=p["sidebar"])
        self.chat_list.configure(bg=p["sidebar"], fg=p["text"], selectbackground=p["select"], selectforeground=p["text"])
        self.side_scroll.configure(bg=p["sidebar"], troughcolor=p["sidebar"], highlightthickness=0, bd=0)
        self.footer.configure(bg=p["sidebar"])
        self.status_lbl.configure(bg=p["sidebar"], fg=p["muted"])
        self.mem_btn.configure(bg=p["sidebar"], fg=p["text"], activebackground=p["panel"], activeforeground=p["text"])
        self.settings_btn.configure(bg=p["sidebar"], fg=p["text"], activebackground=p["panel"], activeforeground=p["text"])
        self.credit.configure(bg=p["sidebar"], fg=p["muted"])
        self.main.configure(bg=p["bg"])
        self.header.configure(bg=p["bg"])
        self.menu_btn.configure(bg=p["bg"], fg=p["text"], activebackground=p["panel"], activeforeground=p["text"])
        self.model_btn.configure(bg=p["bg"], fg=p["text"], activebackground=p["panel"], activeforeground=p["text"])
        self.header_new_btn.configure(bg=p["bg"], fg=p["text"], activebackground=p["panel"], activeforeground=p["text"])
        self.chat_wrap.configure(bg=p["bg"])
        self.chat_text.configure(bg=p["bg"], fg=p["text"], insertbackground=p["text"])
        self.chat_text.tag_configure("user", justify="right", background=p["user"], foreground=p["text"],
                                     font=("Segoe UI", 11), lmargin1=90, lmargin2=90, rmargin=8, spacing1=8, spacing3=8)
        self.chat_text.tag_configure("assistant", justify="left", background=p["bg"], foreground=p["text"],
                                     font=("Segoe UI", 11), lmargin1=4, lmargin2=4, rmargin=40, spacing1=4, spacing3=8)
        self.chat_text.tag_configure("muted", foreground=p["muted"], font=("Segoe UI", 11))
        self.chat_scroll.configure(bg=p["bg"], troughcolor=p["bg"], highlightthickness=0, bd=0)
        self.input_area.configure(bg=p["bg"])
        self.pill.configure(bg=p["panel"], highlightbackground=p["border"])
        self.attach_chip.configure(bg=p["bg"], fg=p["muted"])
        self.attach_btn.configure(bg=p["panel"], fg=p["text"], activebackground=p["panel"], activeforeground=p["text"])
        self.input_text.configure(bg=p["panel"], fg=p["text"], insertbackground=p["text"])
        self.send_btn.configure(bg=p["send_bg"], fg=p["send_fg"], activebackground=p["send_bg"],
                                activeforeground=p["send_fg"], disabledforeground=p["muted"])
        self.bottom_credit.configure(bg=p["bg"], fg=p["muted"])
        self.update_model_button()
        self.update_status()
        self._update_send_state()
        if self.welcome_frame is not None:
            self.show_welcome(True)

    # ---------- sidebar / chats ----------
    def refresh_sidebar(self):
        chats = self.db.chats()
        self.chat_list.delete(0, "end")
        self._chat_ids = []
        sel = None
        for i, (cid, title) in enumerate(chats):
            self.chat_list.insert("end", "  " + title)
            self._chat_ids.append(cid)
            if cid == self.current_chat_id:
                sel = i
        if sel is not None:
            self.chat_list.selection_set(sel)
        self.mem_btn.configure(text="Воспоминания (%d)" % len(self.db.memories()))

    def _on_chat_select(self, event=None):
        if self.sending:
            return
        sel = self.chat_list.curselection()
        if not sel or sel[0] >= len(getattr(self, "_chat_ids", [])):
            return
        cid = self._chat_ids[sel[0]]
        if cid == self.current_chat_id:
            return
        self.current_chat_id = cid
        self.load_history()
        self.update_status()

    def _chat_context_menu(self, event):
        idx = self.chat_list.nearest(event.y)
        if idx < 0 or idx >= len(getattr(self, "_chat_ids", [])):
            return
        self.chat_list.selection_clear(0, "end")
        self.chat_list.selection_set(idx)
        cid = self._chat_ids[idx]
        title = self.chat_list.get(idx).strip()
        m = tk.Menu(self, tearoff=0)
        m.add_command(label="Удалить чат", command=lambda: self.confirm_delete_chat(cid, title))
        try:
            m.tk_popup(event.x_root, event.y_root)
        finally:
            m.grab_release()

    def confirm_delete_chat(self, cid, title):
        if self.sending:
            return
        if messagebox.askyesno("Удалить чат?", title, parent=self):
            self.db.delete_chat(cid)
            if self.current_chat_id == cid:
                chats = self.db.chats()
                self.current_chat_id = chats[0][0] if chats else 0
                self.load_history()
            self.refresh_sidebar()
            self.update_status()

    def new_chat(self):
        if self.sending:
            return
        self.current_chat_id = 0
        self.load_history()
        self.refresh_sidebar()
        self.update_status()
        self.input_text.focus_set()

    def toggle_sidebar(self):
        if self.sidebar_visible:
            self.sidebar.pack_forget()
        else:
            self.sidebar.pack(side="left", fill="y", before=self.main)
        self.sidebar_visible = not self.sidebar_visible

    # ---------- model ----------
    def update_model_button(self):
        self.model_btn.configure(text=(self.cfg.get("model") or DEFAULT_MODEL) + "  ▾")

    def show_model_menu(self):
        entries = all_model_entries(self.cfg)
        m = tk.Menu(self, tearoff=0)
        cur_pid = self.cfg.get("active_provider_id")
        cur_model = self.cfg.get("model") or DEFAULT_MODEL
        var = tk.StringVar(value="%s|%s" % (cur_pid, cur_model))
        m._var = var
        for prov, model, active, label in entries:
            val = "%s|%s" % (prov["id"], model)
            m.add_radiobutton(label=label, variable=var, value=val,
                              command=lambda p=prov["id"], mm=model: self.select_model(p, mm))
        m.add_separator()
        m.add_command(label="API-ключи и модели…", command=self.open_api_window)
        x = self.model_btn.winfo_rootx()
        y = self.model_btn.winfo_rooty() + self.model_btn.winfo_height()
        try:
            m.tk_popup(x, y)
        finally:
            m.grab_release()

    def select_model(self, pid, model):
        self.cfg["active_provider_id"] = pid
        self.cfg["model"] = model
        save_config(self.cfg)
        self.update_model_button()
        self.update_status()

    # ---------- chat rendering ----------
    def show_welcome(self, show):
        p = self.pal
        if self.welcome_frame is not None:
            try:
                self.welcome_frame.destroy()
            except Exception:
                pass
            self.welcome_frame = None
        if show:
            try:
                self.chat_text.pack_forget()
                self.chat_scroll.pack_forget()
            except Exception:
                pass
            w = tk.Frame(self.chat_wrap, bg=p["bg"])
            self.welcome_frame = w
            w.place(relx=0.0, rely=0.0, relwidth=1.0, relheight=1.0)
            inner = tk.Frame(w, bg=p["bg"])
            inner.place(relx=0.5, rely=0.42, anchor="center")
            logo = None
            try:
                if os.path.exists(LOGO_PATH):
                    if not hasattr(self, "logo64") or self.logo64 is None:
                        self.logo64 = tk.PhotoImage(file=LOGO_PATH)
                    logo = tk.Label(inner, image=self.logo64, bg=p["bg"], bd=0)
            except Exception:
                logo = None
            if logo is None:
                logo = tk.Label(inner, text="TH", bg=p["accent"], fg="#FFFFFF", font=("Segoe UI", 22, "bold"),
                                width=4, height=1, padx=8, pady=10)
            logo.pack()
            tk.Label(inner, text="Чем помочь?", bg=p["bg"], fg=p["text"],
                     font=("Segoe UI", 20, "bold")).pack(pady=(14, 4))
            tk.Label(inner, text="Спроси что-нибудь или выбери подсказку", bg=p["bg"], fg=p["muted"],
                     font=("Segoe UI", 10)).pack(pady=(0, 16))
            grid = tk.Frame(inner, bg=p["bg"])
            grid.pack()
            chips = ["Придумай идею подарка", "Помоги с кодом", "Составь план на день", "Объясни простыми словами"]
            for i, text in enumerate(chips):
                b = tk.Button(grid, text=text, bg=p["panel"], fg=p["text"], relief="flat", bd=1,
                              highlightbackground=p["border"], font=("Segoe UI", 10), cursor="hand2",
                              padx=14, pady=8, activebackground=p["select"], activeforeground=p["text"],
                              command=lambda t=text: self.fill_input(t))
                b.grid(row=i // 2, column=i % 2, padx=5, pady=5, sticky="nsew")
            grid.grid_columnconfigure(0, weight=1)
            grid.grid_columnconfigure(1, weight=1)
        else:
            try:
                if not self.chat_text.winfo_ismapped():
                    self.chat_text.pack(side="left", fill="both", expand=True)
                    self.chat_scroll.pack(side="right", fill="y")
            except Exception:
                pass

    def fill_input(self, text):
        self.input_text.delete("1.0", "end")
        self.input_text.insert("1.0", text)
        self.input_text.focus_set()
        self._update_send_state()

    def _render_messages(self):
        p = self.pal
        self.chat_text.configure(state="normal")
        self.chat_text.delete("1.0", "end")
        self.chat_text.configure(state="disabled")

    def append_message(self, role, text):
        self.chat_text.configure(state="normal")
        if role == "user":
            self.chat_text.insert("end", "\n" + text + "\n", "user")
        else:
            self.chat_text.insert("end", text + "\n", "assistant")
        self.chat_text.configure(state="disabled")
        self.chat_text.see("end")

    def load_history(self):
        self._render_messages()
        msgs = self.db.last(self.current_chat_id, DISPLAY_LIMIT) if self.current_chat_id else []
        if not msgs:
            self.show_welcome(True)
            return
        self.show_welcome(False)
        self.chat_text.configure(state="normal")
        self.chat_text.delete("1.0", "end")
        self.chat_text.configure(state="disabled")
        for item in msgs:
            role, content = item[1], item[2]
            self.append_message(role, content)

    def _on_return(self, event):
        if event.state & 0x0001:
            return None
        self.send_message()
        return "break"

    def _on_shift_return(self, event):
        return None

    def _update_send_state(self):
        has = bool(self.input_text.get("1.0", "end").strip())
        if self.sending:
            self.send_btn.configure(state="disabled", text="…")
        elif has:
            self.send_btn.configure(state="normal", text="↑")
        else:
            self.send_btn.configure(state="normal", text="↑")

    # ---------- attachments ----------
    def pick_attachment(self):
        if self.sending:
            return
        path = tk.filedialog.askopenfilename(
            parent=self, title="Прикрепить файл",
            filetypes=[
                ("Картинки и документы", "*.jpg *.jpeg *.png *.gif *.webp *.pdf *.doc *.docx *.ppt *.pptx *.xls *.xlsx *.txt *.md *.csv *.json *.epub"),
                ("Изображения", "*.jpg *.jpeg *.png *.gif *.webp"),
                ("Документы", "*.pdf *.doc *.docx *.ppt *.pptx *.xls *.xlsx *.txt *.md *.csv *.json *.epub"),
                ("Все файлы", "*.*"),
            ])
        if not path:
            return
        try:
            name = os.path.basename(path)
            ext = os.path.splitext(name)[1].lower()
            mime = mimetypes.guess_type(path)[0] or "application/octet-stream"
            images = {".jpg", ".jpeg", ".png", ".gif", ".webp"}
            docs = {".pdf", ".doc", ".docx", ".ppt", ".pptx", ".xls", ".xlsx", ".txt", ".md", ".csv", ".json", ".epub", ".mobi"}
            if ext not in images and ext not in docs:
                messagebox.showinfo("Файл", "Этот тип файла не поддерживается.\nМожно: JPG, PNG, GIF, WebP, PDF, Word, PowerPoint, Excel, TXT, MD, CSV, JSON, EPUB.", parent=self)
                return
            size = os.path.getsize(path)
            if size > 60 * 1024 * 1024:
                messagebox.showinfo("Файл", "Файл больше 60 МБ. Выбери файл поменьше.", parent=self)
                return
            with open(path, "rb") as f:
                data = f.read()
            is_image = ext in images
            rich = ext in {".pdf", ".doc", ".docx", ".ppt", ".pptx"}
            self.pending_attachment = {
                "data": data, "name": name, "mime": mime, "image": is_image,
                "purpose": "user_data" if (is_image or not rich) else "rich_layout_recognition",
            }
            self.attach_chip.configure(text="📎 %s   ✕" % name)
            self.attach_chip.pack(fill="x", pady=(0, 2), before=self.pill)
        except Exception as e:
            messagebox.showerror("Файл", "Не удалось прикрепить: %s" % e, parent=self)

    def clear_attachment(self):
        self.pending_attachment = None
        try:
            self.attach_chip.pack_forget()
        except Exception:
            pass

    # ---------- sending ----------
    def send_message(self):
        if self.sending:
            return
        raw_text = self.input_text.get("1.0", "end").strip()
        att = getattr(self, "pending_attachment", None)
        if not raw_text and att is None:
            return
        prov = active_provider(self.cfg)
        if not prov.get("key", "").strip():
            messagebox.showinfo("API-ключ", "Сначала добавь API-ключ в настройках.", parent=self)
            self.open_api_window()
            return
        if att is not None and is_deepseek_provider(prov) and (self.cfg.get("model") or DEFAULT_MODEL) != "deepseek-flash":
            self.cfg["model"] = "deepseek-flash"
            save_config(self.cfg)
            self.update_model_button()
        if not raw_text:
            raw_text = "Что на этом изображении?" if att.get("image") else "Прочитай документ и кратко перескажи главное."
        text = raw_text if att is None else (raw_text + "\n📎 " + att["name"])
        self.pending_attachment = None
        try:
            self.attach_chip.pack_forget()
        except Exception:
            pass
        self.sending = True
        self.send_btn.configure(state="disabled")
        self.input_text.delete("1.0", "end")
        if self.welcome_frame is not None:
            self.show_welcome(False)
        if not self.current_chat_id or self.db.chat(self.current_chat_id) is None:
            self.current_chat_id = self.db.create_chat(make_title(raw_text))
        elif self.db.count(self.current_chat_id) == 0:
            self.db.touch_chat(self.current_chat_id, make_title(raw_text))
        self.append_message("user", text)
        user_mid = self.db.add(self.current_chat_id, "user", text, 0)
        self.refresh_sidebar()
        self.update_status()
        self.chat_text.configure(state="normal")
        self.chat_text.insert("end", "\nДумает…\n", "muted")
        self.chat_text.configure(state="disabled")
        self.chat_text.see("end")
        chat_id = self.current_chat_id
        cfg_snapshot = json.loads(json.dumps(self.cfg, ensure_ascii=False))
        threading.Thread(target=self._worker, args=(chat_id, text, user_mid, cfg_snapshot, att), daemon=True).start()

    def _worker(self, chat_id, text, user_mid, cfg, att=None):
        try:
            db_local = ChatDb(self.db.path)
            prov = provider_for_model(cfg, cfg.get("model") or DEFAULT_MODEL)
            system_prompt = build_system_prompt(cfg, db_local)
            inline_data = None
            if att is not None:
                if is_deepseek_provider(prov):
                    fid = upload_file(prov, att["data"], att["name"], att["mime"], att["purpose"])
                    db_local.set_attachment(user_mid, fid)
                elif att.get("image"):
                    inline_data = "data:%s;base64,%s" % (
                        att["mime"], base64.b64encode(att["data"]).decode("ascii"))
                else:
                    raise RuntimeError("документы поддерживаются только через DeepSeek API")
            rows = db_local.last(chat_id, clamp_context(cfg.get("context_limit", 500)))
            ctx = []
            for item in rows:
                mid, role, content, _tokens, attachment = item
                if inline_data and mid == user_mid and role == "user":
                    attachment = inline_data
                ctx.append((role, content, attachment or ""))
            answer, tokens = call_chat(prov, cfg.get("model") or DEFAULT_MODEL, system_prompt, ctx)
            db_local.add(chat_id, "assistant", answer, tokens)
            self.after(0, lambda: self._on_answer(chat_id, answer, cfg))
            if cfg.get("memory_enabled", True) and cfg.get("auto_memory", True):
                try:
                    mem_text = text if att is None else (text + " [вложение: " + att["name"] + "]")
                    extract_memories(cfg, db_local, mem_text, answer)
                    self.after(0, self.update_status)
                    self.after(0, self.refresh_sidebar)
                except Exception:
                    pass
        except Exception as e:
            self.after(0, lambda err=str(e): self._on_error(chat_id, user_mid, text, err, att))

    def _on_answer(self, chat_id, answer, cfg):
        self.sending = False
        if self.current_chat_id == chat_id:
            # remove thinking line by re-rendering last messages from DB
            self._render_messages()
            self.show_welcome(False)
            for item in self.db.last(chat_id, DISPLAY_LIMIT):
                self.append_message(item[1], item[2])
        self._update_send_state()
        self.refresh_sidebar()
        self.update_status()
        self.refresh_balances()
        if cfg.get("voice_reply", False):
            speak_windows(answer, cfg.get("tts_voice", ""), cfg.get("tts_rate", 1.0))

    def _on_error(self, chat_id, user_mid, text, err, att=None):
        self.sending = False
        try:
            self.db.delete_message(user_mid)
        except Exception:
            pass
        if self.current_chat_id == chat_id:
            self._render_messages()
            self.show_welcome(False)
            for item in self.db.last(chat_id, DISPLAY_LIMIT):
                self.append_message(item[1], item[2])
            self.append_message("assistant", "Ошибка: " + err)
        self.input_text.delete("1.0", "end")
        self.input_text.insert("1.0", text)
        if att is not None and getattr(self, "pending_attachment", None) is None:
            self.pending_attachment = att
            self.attach_chip.configure(text="📎 %s   ✕" % att["name"])
            self.attach_chip.pack(fill="x", pady=(0, 2), before=self.pill)
        self._update_send_state()
        self.update_status()

    def update_status(self):
        n = self.db.count(self.current_chat_id) if self.current_chat_id else 0
        mem = ("память %d" % len(self.db.memories())) if self.cfg.get("memory_enabled", True) else "память выкл"
        ap = active_provider(self.cfg)
        bal = self.balance.get(ap["id"], "")
        bal_line = (" · баланс: " + bal) if bal else ""
        self.status_lbl.configure(text="В контекст: %s · в чате: %s · токенов: %s\n%s%s" % (
            clamp_context(self.cfg.get("context_limit", 500)), n, self.db.total_tokens(), mem, bal_line))
        self.mem_btn.configure(text="Воспоминания (%d)" % len(self.db.memories()))
        self.update_model_button()

    # ---------- helpers windows ----------
    def _palette(self):
        return self.pal

    def _style_toplevel(self, win, title, w=560, h=620):
        win.title(title)
        win.configure(bg=self.pal["bg"])
        win.transient(self)
        win.geometry("%dx%d" % (w, h))
        win.minsize(420, 360)
        try:
            win.grab_set()
        except Exception:
            pass
        return win

    def _scroll_frame(self, parent):
        p = self.pal
        wrap = tk.Frame(parent, bg=p["bg"])
        wrap.pack(fill="both", expand=True, padx=14, pady=10)
        canvas = tk.Canvas(wrap, bg=p["bg"], highlightthickness=0, bd=0)
        sb = tk.Scrollbar(wrap, command=canvas.yview, bg=p["bg"], troughcolor=p["bg"], highlightthickness=0, bd=0)
        inner = tk.Frame(canvas, bg=p["bg"])
        inner_id = canvas.create_window((0, 0), window=inner, anchor="nw")
        def on_conf(e):
            canvas.configure(scrollregion=canvas.bbox("all"))
        def on_canvas(e):
            canvas.itemconfigure(inner_id, width=e.width)
        inner.bind("<Configure>", on_conf)
        canvas.bind("<Configure>", on_canvas)
        canvas.configure(yscrollcommand=sb.set)
        canvas.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")
        def wheel(e):
            delta = -1 if e.delta > 0 else 1
            canvas.yview_scroll(delta, "units")
        def on_wheel(e):
            try:
                widget = win.winfo_containing(e.x_root, e.y_root)
                if widget is not None and str(widget).startswith(str(wrap)):
                    canvas.yview_scroll(-1 if e.delta > 0 else 1, "units")
            except Exception:
                pass
        canvas.bind_all("<MouseWheel>", on_wheel)
        return inner
    # replaced below by optional wheel helper
    def _settings_row(self, parent, title, subtitle, value, color=None, command=None, red=False):
        p = self.pal
        outer = tk.Frame(parent, bg=p["panel"], highlightthickness=1, highlightbackground=p["border"], bd=0)
        outer.pack(fill="x", pady=4)
        row = tk.Frame(outer, bg=p["panel"], cursor="hand2")
        row.pack(fill="x", padx=14, pady=10)
        left = tk.Frame(row, bg=p["panel"])
        left.pack(side="left", fill="x", expand=True)
        t = tk.Label(left, text=title, bg=p["panel"], fg=p["red"] if red else p["text"],
                     font=("Segoe UI", 11, "bold"), anchor="w", justify="left")
        t.pack(fill="x")
        if subtitle:
            s = tk.Label(left, text=subtitle, bg=p["panel"], fg=p["muted"], font=("Segoe UI", 9),
                         anchor="w", justify="left", wraplength=380)
            s.pack(fill="x", pady=(2, 0))
        v = tk.Label(row, text=(str(value) + "  ›") if value not in (None, "") else "›",
                     bg=p["panel"], fg=p["muted"], font=("Segoe UI", 9))
        v.pack(side="right", padx=(8, 0))
        def bind_all(w):
            w.bind("<Button-1>", lambda e: command() if command else None)
            w.configure(cursor="hand2")
            for ch in w.winfo_children():
                bind_all(ch)
        if command:
            bind_all(row)
        return outer

    def _title_label(self, parent, text, size=18, bold=True, color=None):
        p = self.pal
        return tk.Label(parent, text=text, bg=p["bg"], fg=color or p["text"],
                        font=("Segoe UI", size, "bold" if bold else "normal"), anchor="w", justify="left")

    def open_settings(self):
        p = self.pal
        win = tk.Toplevel(self)
        self._style_toplevel(win, "Настройки", 580, 680)
        inner = self._scroll_frame(win)
        tk.Label(inner, text="Настройки", bg=p["bg"], fg=p["text"], font=("Segoe UI", 20, "bold"), anchor="w").pack(fill="x", pady=(0, 10))
        prov = active_provider(self.cfg)
        key_count = sum(1 for q in self.cfg["providers"] if q.get("key", "").strip())
        self._settings_row(inner, "API-ключи и модели", "DeepSeek, OpenAI, OpenRouter и другие API", str(key_count),
                           command=lambda: (win.destroy(), self.open_api_window()))
        self._settings_row(inner, "Персонализация", "Стиль, тон, эмодзи, пользовательские инструкции", "",
                           command=lambda: (win.destroy(), self.open_personalization_window()))
        mem_sub = ("Включена" if self.cfg.get("memory_enabled", True) else "Выключена") + (", авто" if self.cfg.get("auto_memory", True) else "")
        self._settings_row(inner, "Память", mem_sub, str(len(self.db.memories())),
                           command=lambda: (win.destroy(), self.open_memory_window()))
        voice_sub = "Озвучка включена" if self.cfg.get("voice_reply") else "Озвучка выключена"
        self._settings_row(inner, "Голос", voice_sub, "", command=lambda: (win.destroy(), self.open_voice_window()))
        self._settings_row(inner, "Тема", "Чёрная или белая", "Белая" if self.cfg.get("theme") == "light" else "Чёрная",
                           command=lambda: self.open_theme_window(win))
        self._settings_row(inner, "Контекст", "Сколько последних сообщений отправлять в модель", str(self.cfg.get("context_limit", 500)),
                           command=lambda: (win.destroy(), self.open_context_window()))
        self._settings_row(inner, "Активный API", "%s · %s" % (prov["name"], self.cfg.get("model")), chat_endpoint(prov["base"]),
                           command=lambda: (win.destroy(), self.open_api_window()))
        self._settings_row(inner, "Импорт старого чата", "Добавить диалог по ссылке chat.deepseek.com/share/…", "",
                           command=lambda: (win.destroy(), self.import_link_dialog()))
        self._settings_row(inner, "Очистить кэш", "Удалить все чаты и сообщения", "", red=True,
                           command=lambda: (win.destroy(), self.confirm_clear_cache()))
        self._settings_row(inner, "О приложении", "TopHub · by vltng", "", command=None)
        tk.Button(inner, text="Закрыть", command=win.destroy, bg=p["panel"], fg=p["text"], relief="flat",
                  font=("Segoe UI", 10), padx=16, pady=6).pack(pady=12, anchor="e")

    # ---------- API window ----------
    def open_api_window(self):
        p = self.pal
        win = tk.Toplevel(self)
        self._style_toplevel(win, "API-ключи и модели", 620, 480)
        tk.Label(win, text="API-ключи и модели", bg=p["bg"], fg=p["text"], font=("Segoe UI", 16, "bold"), anchor="w").pack(fill="x", padx=16, pady=(14, 2))
        tk.Label(win, text="OpenAI-совместимые API. Ключи хранятся только на этом компьютере.", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", padx=16, pady=(0, 8))
        lb = tk.Listbox(win, bg=p["sidebar"], fg=p["text"], selectbackground=p["select"], selectforeground=p["text"],
                        relief="flat", bd=0, highlightthickness=0, font=("Segoe UI", 10), activestyle="none")
        lb.pack(fill="both", expand=True, padx=16, pady=4)
        def refresh():
            lb.delete(0, "end")
            aid = self.cfg.get("active_provider_id")
            for q in self.cfg["providers"]:
                mask = ("••••" + q["key"][-4:]) if len(q["key"]) > 6 else ("нет ключа" if not q["key"] else "••••")
                bal = self.balance.get(q["id"], "")
                lb.insert("end", "%s %s\n    %s · %s%s\n    Модели: %s" % (
                    "★" if q["id"] == aid else "☆", q["name"], q["base"], mask,
                    ("\n    Остаток: " + bal) if bal else "", ", ".join(q["models"])))
        def get_sel():
            s = lb.curselection()
            if not s or s[0] >= len(self.cfg["providers"]):
                return None
            return self.cfg["providers"][s[0]]
        def form(existing=None):
            self.open_provider_form(win, existing, refresh)
        btns = tk.Frame(win, bg=p["bg"])
        btns.pack(fill="x", padx=16, pady=10)
        def b(text, cmd):
            return tk.Button(btns, text=text, command=cmd, bg=p["panel"], fg=p["text"], relief="flat", padx=12, pady=6, font=("Segoe UI", 10))
        b("＋ Добавить API", lambda: form(None)).pack(side="left")
        b("Изменить", lambda: get_sel() and form(get_sel())).pack(side="left", padx=6)
        b("Проверить баланс", lambda: (self.refresh_balances())).pack(side="left", padx=6)
        def make_active():
            q = get_sel()
            if not q:
                return
            self.select_model(q["id"], q["models"][0] if q["models"] else DEFAULT_MODEL)
            refresh()
        b("Сделать активным", make_active).pack(side="left", padx=6)
        def delete():
            q = get_sel()
            if not q:
                return
            if len(self.cfg["providers"]) <= 1:
                messagebox.showinfo("API", "Нужен хотя бы один API.", parent=win)
                return
            if messagebox.askyesno("Удалить API?", q["name"] + "\n" + q["base"], parent=win):
                self.cfg["providers"] = [x for x in self.cfg["providers"] if x["id"] != q["id"]]
                _ensure_providers(self.cfg)
                ap = active_provider(self.cfg)
                self.cfg["model"] = ap["models"][0] if ap["models"] else DEFAULT_MODEL
                save_config(self.cfg)
                refresh()
                self.update_status()
        b("Удалить", delete).pack(side="left", padx=6)
        def close_api():
            self._api_refresh = None
            win.destroy()
        b("Закрыть", close_api).pack(side="right")
        win.protocol("WM_DELETE_WINDOW", close_api)
        lb.bind("<Double-Button-1>", lambda e: get_sel() and form(get_sel()))
        self._api_refresh = refresh
        refresh()
        self.refresh_balances()

    def open_provider_form(self, parent, existing, on_done):
        p = self.pal
        win = tk.Toplevel(parent)
        win.title("Изменить API" if existing else "Новый API")
        win.configure(bg=p["bg"])
        win.transient(parent)
        win.geometry("520x430")
        fields = {}
        def add_field(label, key, value="", hint="", secret=False):
            tk.Label(win, text=label, bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", padx=18, pady=(10, 2))
            e = tk.Entry(win, bg=p["panel"], fg=p["text"], insertbackground=p["text"], relief="flat",
                         highlightthickness=1, highlightbackground=p["border"], font=("Segoe UI", 10), show="•" if secret else "")
            e.insert(0, value)
            e.pack(fill="x", padx=18, ipady=6)
            fields[key] = e
        add_field("Название (DeepSeek, OpenAI, OpenRouter…)", "name", (existing or {}).get("name", ""))
        add_field("Базовый URL API (OpenAI-совместимый)", "base", (existing or {}).get("base", DEFAULT_BASE))
        add_field("API-ключ", "key", (existing or {}).get("key", ""), secret=True)
        add_field("Модели через запятую", "models", ",".join((existing or {}).get("models", [])), hint="deepseek-flash, deepseek-v4-pro")
        def save():
            name = fields["name"].get().strip()
            base = fields["base"].get().strip() or DEFAULT_BASE
            key = fields["key"].get().strip()
            models = split_models(fields["models"].get())
            if not name:
                messagebox.showinfo("API", "Введи название.", parent=win)
                return
            if not models:
                if "deepseek" in name.lower():
                    models = list(DEEPSEEK_MODELS)
                else:
                    messagebox.showinfo("API", "Укажи хотя бы одну модель.", parent=win)
                    return
            if existing is not None:
                q = existing
            else:
                q = {"id": "p%d" % int(time.time() * 1000), "name": "", "base": "", "key": "", "models": []}
                self.cfg["providers"].append(q)
            q["name"] = name
            q["base"] = base
            q["key"] = key
            q["models"] = models
            if existing is None:
                self.cfg["active_provider_id"] = q["id"]
                self.cfg["model"] = models[0]
            save_config(self.cfg)
            self.update_status()
            win.destroy()
            if on_done:
                on_done()
        bar = tk.Frame(win, bg=p["bg"])
        bar.pack(fill="x", padx=18, pady=14)
        tk.Button(bar, text="Сохранить", command=save, bg=p["accent"], fg="#FFFFFF", relief="flat", font=("Segoe UI", 10, "bold"), padx=16, pady=6).pack(side="left")
        tk.Button(bar, text="Отмена", command=win.destroy, bg=p["panel"], fg=p["text"], relief="flat", font=("Segoe UI", 10), padx=16, pady=6).pack(side="right")

    # ---------- personalization ----------
    def open_personalization_window(self):
        p = self.pal
        win = tk.Toplevel(self)
        self._style_toplevel(win, "Персонализация", 640, 700)
        inner = self._scroll_frame(win)
        tk.Label(inner, text="Персонализация", bg=p["bg"], fg=p["text"], font=("Segoe UI", 18, "bold"), anchor="w").pack(fill="x")
        tk.Label(inner, text="Выбери, что помощник будет запоминать и как он будет отвечать", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", pady=(2, 8))
        specs = [
            ("p_style", "Базовый стиль и тон", "Выбери общий тон ответов", STYLE_OPTS),
            ("p_friend", "Дружелюбие", "Насколько дружелюбными будут ответы", FRIEND_OPTS),
            ("p_enthus", "Энтузиазм", "Насколько жизнерадостными будут ответы", ENTHUS_OPTS),
            ("p_emoji", "Эмодзи", "Как часто использовать эмодзи в ответах", EMOJI_OPTS),
            ("p_visual", "Визуальные ответы", "Стандартные ответы или больше визуального контента", VISUAL_OPTS),
            ("p_lists", "Заголовки и списки", "Как часто использовать заголовки и списки", LIST_OPTS),
        ]
        temp = {k: str(self.cfg.get(k, "0")) for k, _, _, _ in specs}
        def make_option(key, title, desc, opts):
            row = tk.Frame(inner, bg=p["bg"])
            row.pack(fill="x", pady=6)
            left = tk.Frame(row, bg=p["bg"])
            left.pack(side="left", fill="x", expand=True)
            tk.Label(left, text=title, bg=p["bg"], fg=p["text"], font=("Segoe UI", 10, "bold"), anchor="w").pack(fill="x")
            tk.Label(left, text=desc, bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w", wraplength=400, justify="left").pack(fill="x")
            try:
                idx = int(temp[key])
            except Exception:
                idx = 0
            if idx < 0 or idx >= len(opts):
                idx = 0
            btn = tk.Button(row, text=opts[idx] + "  ▾", bg=p["bg"], fg=p["text"], relief="flat",
                            highlightthickness=1, highlightbackground=p["border"], font=("Segoe UI", 9),
                            padx=10, pady=5, cursor="hand2")
            btn.pack(side="right")
            def open_menu(b=btn, key=key, opts=opts):
                m = tk.Menu(b, tearoff=0)
                v = tk.StringVar(value=temp[key])
                m._var = v
                cur = int(temp[key]) if temp[key].isdigit() and int(temp[key]) < len(opts) else 0
                for i, opt in enumerate(opts):
                    m.add_radiobutton(label=opt, variable=v, value=str(i),
                                      command=lambda i=i: (temp.__setitem__(key, str(i)), b.configure(text=opts[i] + "  ▾")))
                try:
                    m.tk_popup(b.winfo_rootx(), b.winfo_rooty() + b.winfo_height())
                finally:
                    m.grab_release()
            btn.configure(command=open_menu)
            tk.Frame(inner, bg=p["border"], height=1).pack(fill="x", pady=(6, 2))
        for s in specs:
            make_option(*s)
        tk.Label(inner, text="Пользовательские инструкции", bg=p["bg"], fg=p["text"], font=("Segoe UI", 11, "bold"), anchor="w").pack(fill="x", pady=(14, 2))
        tk.Label(inner, text="Добавь инструкции и контекст для всех чатов", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", pady=(0, 4))
        instr = tk.Text(inner, height=6, wrap="word", bg=p["panel"], fg=p["text"], insertbackground=p["text"],
                        relief="flat", highlightthickness=1, highlightbackground=p["border"], font=("Segoe UI", 10), padx=10, pady=8)
        instr.insert("1.0", str(self.cfg.get("system_prompt", DEFAULT_SYSTEM)))
        instr.pack(fill="x", pady=4)
        def save():
            for k in temp:
                self.cfg[k] = temp[k]
            self.cfg["system_prompt"] = instr.get("1.0", "end").strip()
            save_config(self.cfg)
            win.destroy()
        tk.Button(inner, text="Сохранить", command=save, bg=p["accent"], fg="#FFFFFF", relief="flat",
                  font=("Segoe UI", 10, "bold"), padx=16, pady=6).pack(anchor="e", pady=12)

    # ---------- memory ----------
    def open_memory_window(self):
        p = self.pal
        win = tk.Toplevel(self)
        self._style_toplevel(win, "Память", 560, 520)
        tk.Label(win, text="Память", bg=p["bg"], fg=p["text"], font=("Segoe UI", 18, "bold"), anchor="w").pack(fill="x", padx=16, pady=(14, 2))
        tk.Label(win, text="Помощник запоминает предпочтения и важные факты из чатов и использует их в ответах.",
                 bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w", wraplength=500, justify="left").pack(fill="x", padx=16, pady=(0, 8))
        en_var = tk.BooleanVar(value=bool(self.cfg.get("memory_enabled", True)))
        auto_var = tk.BooleanVar(value=bool(self.cfg.get("auto_memory", True)))
        for text, var in (("Включить память", en_var), ("Автоматически запоминать важное из чатов", auto_var)):
            tk.Checkbutton(win, text=text, variable=var, bg=p["bg"], fg=p["text"], selectcolor=p["panel"],
                           activebackground=p["bg"], activeforeground=p["text"], anchor="w", font=("Segoe UI", 10)).pack(fill="x", padx=14, pady=2)
        tk.Label(win, text="Воспоминания", bg=p["bg"], fg=p["text"], font=("Segoe UI", 11, "bold"), anchor="w").pack(fill="x", padx=16, pady=(10, 4))
        lb = tk.Listbox(win, bg=p["sidebar"], fg=p["text"], selectbackground=p["select"], selectforeground=p["text"],
                        relief="flat", bd=0, highlightthickness=0, font=("Segoe UI", 10))
        lb.pack(fill="both", expand=True, padx=16, pady=4)
        mems = []
        def refresh():
            mems.clear()
            lb.delete(0, "end")
            for mid, text in self.db.memories():
                mems.append(mid)
                lb.insert("end", text)
        def add():
            t = simpledialog.askstring("Новое воспоминание", "Что запомнить о тебе?", parent=win)
            if t and len(t.strip()) >= 2:
                self.db.add_memory(t.strip())
                refresh()
                self.update_status()
        def delete_sel():
            s = lb.curselection()
            if s and s[0] < len(mems):
                self.db.delete_memory(mems[s[0]])
                refresh()
                self.update_status()
        def clear_all():
            if messagebox.askyesno("Удалить все воспоминания?", "Сохранённые факты о тебе будут удалены.", parent=win):
                self.db.clear_memories()
                refresh()
                self.update_status()
        bar = tk.Frame(win, bg=p["bg"])
        bar.pack(fill="x", padx=16, pady=8)
        def b(text, cmd):
            return tk.Button(bar, text=text, command=cmd, bg=p["panel"], fg=p["text"], relief="flat", padx=10, pady=5, font=("Segoe UI", 9))
        b("Добавить", add).pack(side="left")
        b("Удалить", delete_sel).pack(side="left", padx=6)
        b("Удалить все", clear_all).pack(side="left")
        def save():
            self.cfg["memory_enabled"] = bool(en_var.get())
            self.cfg["auto_memory"] = bool(auto_var.get())
            save_config(self.cfg)
            self.update_status()
            self.refresh_sidebar()
            win.destroy()
        b("Сохранить", save).pack(side="right")
        refresh()

    # ---------- voice ----------
    def open_voice_window(self):
        p = self.pal
        win = tk.Toplevel(self)
        self._style_toplevel(win, "Голос", 600, 560)
        tk.Label(win, text="Голос", bg=p["bg"], fg=p["text"], font=("Segoe UI", 18, "bold"), anchor="w").pack(fill="x", padx=16, pady=(14, 4))
        voice_var = tk.BooleanVar(value=bool(self.cfg.get("voice_reply", False)))
        tk.Checkbutton(win, text="Озвучивать ответы голосом", variable=voice_var, bg=p["bg"], fg=p["text"],
                       selectcolor=p["panel"], activebackground=p["bg"], activeforeground=p["text"],
                       anchor="w", font=("Segoe UI", 10)).pack(fill="x", padx=14, pady=4)
        tk.Label(win, text="Голос Windows (SAPI)", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", padx=16, pady=(12, 2))
        if self.voices_cache is None:
            self.voices_cache = list_windows_voices()
        voice_names = [n for n, _ in self.voices_cache]
        voice_labels = ["Авто (лучший русский голос)"] + ["%s · %s" % (n, c) for n, c in self.voices_cache]
        cur_voice = self.cfg.get("tts_voice", "")
        cur_idx = 0
        for i, n in enumerate(voice_names):
            if n == cur_voice:
                cur_idx = i + 1
        voice_text = tk.StringVar(value=voice_labels[cur_idx] if cur_idx < len(voice_labels) else voice_labels[0])
        voice_btn = tk.Button(win, textvariable=voice_text, anchor="w", bg=p["panel"], fg=p["text"], relief="flat",
                              highlightthickness=1, highlightbackground=p["border"], font=("Segoe UI", 10), padx=12, pady=6)
        voice_btn.pack(fill="x", padx=16, pady=2)
        def pick_voice():
            m = tk.Menu(voice_btn, tearoff=0)
            for i, lab in enumerate(voice_labels):
                m.add_radiobutton(label=lab, variable=voice_text, value=lab,
                                  command=lambda i=i: choose_voice(i))
            try:
                m.tk_popup(voice_btn.winfo_rootx(), voice_btn.winfo_rooty() + voice_btn.winfo_height())
            finally:
                m.grab_release()
        def choose_voice(i):
            selected_voice[0] = voice_names[i - 1] if i > 0 else ""
            voice_text.set(voice_labels[i])
            speak_sample()
        voice_btn.configure(command=pick_voice)
        selected_voice = [voice_names[cur_idx - 1] if cur_idx > 0 else ""]
        if not self.voices_cache:
            tk.Label(win, text="Голоса не найдены (список доступен только в Windows).", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", padx=16, pady=4)
        tk.Label(win, text="Скорость речи", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", padx=16, pady=(12, 2))
        rate_labels = ["0.8×", "1.0×", "1.2×", "1.4×"]
        cur_rate = float(self.cfg.get("tts_rate", 1.0))
        cur_ri = 1
        for i, r in enumerate(RATES):
            if abs(r - cur_rate) < 0.05:
                cur_ri = i
        rate_var = tk.StringVar(value=rate_labels[cur_ri])
        rate_frame = tk.Frame(win, bg=p["bg"])
        rate_frame.pack(fill="x", padx=16)
        rate_btns = []
        def set_rate(i):
            rate_var.set(rate_labels[i])
            for j, rb in enumerate(rate_btns):
                rb.configure(bg=p["accent"] if j == i else p["panel"], fg="#FFFFFF" if j == i else p["text"])
        for i in range(len(RATES)):
            rb = tk.Button(rate_frame, text=rate_labels[i], relief="flat", font=("Segoe UI", 9), padx=10, pady=4,
                           command=lambda i=i: set_rate(i))
            rb.pack(side="left", padx=(0, 5))
            rate_btns.append(rb)
        set_rate(cur_ri)
        def speak_sample():
            i = rate_labels.index(rate_var.get()) if rate_var.get() in rate_labels else 1
            speak_windows("Привет! Так я буду озвучивать ответы.", selected_voice[0], RATES[i])
        tk.Button(win, text="▶  Проверить голос", command=speak_sample, bg=p["bg"], fg=p["accent"], relief="flat",
                  font=("Segoe UI", 10, "bold"), cursor="hand2").pack(anchor="w", padx=14, pady=10)
        note = ("На Windows 10/11 качество зависит от установленных голосов SAPI: русские Microsoft Irina / Pavel звучат естественнее английских. "
                "Добавить голоса можно в Windows: Параметры → Время и язык → Речь → Добавить голоса. "
                "На других системах озвучка недоступна.")
        tk.Label(win, text=note, bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w", wraplength=540, justify="left").pack(fill="x", padx=16, pady=4)
        def save():
            self.cfg["voice_reply"] = bool(voice_var.get())
            self.cfg["tts_voice"] = selected_voice[0]
            i = rate_labels.index(rate_var.get()) if rate_var.get() in rate_labels else 1
            self.cfg["tts_rate"] = RATES[i]
            save_config(self.cfg)
            self.update_status()
            win.destroy()
        bar = tk.Frame(win, bg=p["bg"])
        bar.pack(fill="x", padx=16, pady=12)
        tk.Button(bar, text="Сохранить", command=save, bg=p["accent"], fg="#FFFFFF", relief="flat", font=("Segoe UI", 10, "bold"), padx=14, pady=6).pack(side="left")
        tk.Button(bar, text="Закрыть", command=win.destroy, bg=p["panel"], fg=p["text"], relief="flat", font=("Segoe UI", 10), padx=14, pady=6).pack(side="right")

    # ---------- theme / context / clear / import ----------
    def open_theme_window(self, parent=None):
        p = self.pal
        win = tk.Toplevel(self)
        self._style_toplevel(win, "Тема", 420, 300)
        tk.Label(win, text="Тема", bg=p["bg"], fg=p["text"], font=("Segoe UI", 18, "bold"), anchor="w").pack(fill="x", padx=16, pady=(14, 2))
        tk.Label(win, text="Чёрная или белая", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", padx=16, pady=(0, 8))
        var = tk.StringVar(value=self.cfg.get("theme", "dark"))
        def choose(val):
            var.set(val)
            self.cfg["theme"] = val
            save_config(self.cfg)
            self.apply_theme()
        for val, text in (("dark", "Чёрная"), ("light", "Белая")):
            tk.Radiobutton(win, text=text, value=val, variable=var, command=lambda v=val: choose(v),
                           bg=p["bg"], fg=p["text"], selectcolor=p["panel"], activebackground=p["bg"],
                           activeforeground=p["text"], font=("Segoe UI", 11), anchor="w").pack(fill="x", padx=18, pady=4)
        tk.Button(win, text="Готово", command=win.destroy, bg=p["panel"], fg=p["text"], relief="flat", font=("Segoe UI", 10), padx=14, pady=6).pack(anchor="e", padx=16, pady=16)

    def open_context_window(self):
        p = self.pal
        win = tk.Toplevel(self)
        self._style_toplevel(win, "Контекст", 480, 300)
        tk.Label(win, text="Контекст", bg=p["bg"], fg=p["text"], font=("Segoe UI", 18, "bold"), anchor="w").pack(fill="x", padx=16, pady=(14, 2))
        tk.Label(win, text="Сколько последних сообщений отправлять в модель (2–2000)", bg=p["bg"], fg=p["muted"], font=("Segoe UI", 9), anchor="w").pack(fill="x", padx=16, pady=(0, 8))
        var = tk.StringVar(value=str(self.cfg.get("context_limit", 500)))
        e = tk.Entry(win, textvariable=var, bg=p["panel"], fg=p["text"], insertbackground=p["text"], relief="flat", highlightthickness=1, highlightbackground=p["border"], font=("Segoe UI", 11))
        e.pack(fill="x", padx=16, ipady=6)
        row = tk.Frame(win, bg=p["bg"])
        row.pack(fill="x", padx=16, pady=8)
        def preset(v):
            var.set(str(v))
        for v in PRESETS:
            tk.Button(row, text=str(v), command=lambda v=v: preset(v), bg=p["panel"], fg=p["text"], relief="flat", font=("Segoe UI", 9), padx=6, pady=4).pack(side="left", padx=(0, 4))
        def save():
            try:
                self.cfg["context_limit"] = clamp_context(var.get())
            except Exception:
                pass
            save_config(self.cfg)
            self.update_status()
            win.destroy()
        tk.Button(win, text="Сохранить", command=save, bg=p["accent"], fg="#FFFFFF", relief="flat", font=("Segoe UI", 10, "bold"), padx=14, pady=6).pack(anchor="e", padx=16, pady=12)

    def confirm_clear_cache(self):
        if messagebox.askyesno("Очистить кэш?", "Все чаты и сообщения будут удалены. API-ключи, настройки и воспоминания останутся.", parent=self):
            self.db.clear_all_chats()
            self.current_chat_id = 0
            self.load_history()
            self.refresh_sidebar()
            self.update_status()

    def import_link_dialog(self):
        link = simpledialog.askstring("Импорт старого чата", "Ссылка на общий чат DeepSeek:", parent=self)
        if not link:
            return
        sid = extract_share_id(link)
        if not sid:
            messagebox.showinfo("Импорт", "Не вижу ссылку вида .../share/ID", parent=self)
            return
        if self.sending:
            messagebox.showinfo("Импорт", "Подожди, идёт ответ модели.", parent=self)
            return
        self.sending = True
        def work():
            try:
                items = fetch_share(sid)
                if self.current_chat_id == 0 or self.db.chat(self.current_chat_id) is None:
                    first_user = next((t for r, t in items if r == "user"), None)
                    cid = self.db.create_chat(make_title(first_user) if first_user else "Импорт DeepSeek")
                    self.current_chat_id = cid
                n = self.db.add_many(self.current_chat_id, items)
                self.after(0, lambda: self._after_import(n, None))
            except Exception as e:
                self.after(0, lambda err=str(e): self._after_import(0, err))
        threading.Thread(target=work, daemon=True).start()

    def _after_import(self, n, err):
        self.sending = False
        if err:
            messagebox.showerror("Импорт", "Не удалось импортировать: " + err, parent=self)
        else:
            self.load_history()
            self.refresh_sidebar()
            self.update_status()
            messagebox.showinfo("Импорт", "Импортировано сообщений: %d" % n, parent=self)


def win_contains(event, widget):
    return True


if __name__ == "__main__":
    if "--selftest" in sys.argv:
        selftest()
    else:
        run_gui()
