from __future__ import annotations

import logging
import json
import math
import os
import re
import sqlite3
import threading
import time
from copy import deepcopy
from contextlib import closing
from datetime import date, datetime, timezone
from typing import Any, Callable
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlparse
from urllib.request import Request, urlopen

import yfinance as yf
from curl_cffi import requests as curl_requests
from fastapi import FastAPI

yf.set_tz_cache_location("/tmp/py-yfinance")

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("boubourse.market_data")

SYMBOLS = {
    "ASML.AS", "SAP.DE", "SIE.DE", "MC.PA", "OR.PA", "TTE.PA", "SU.PA",
    "SAN.PA", "AIR.PA", "RMS.PA", "NESN.SW", "AZN.L", "EXSA.DE", "EUNK.DE",
    "EXS1.DE", "MEUD.PA", "EXV1.DE", "EXV3.DE", "EXV4.DE", "EXV6.DE",
}
YAHOO_SOURCE = "YAHOO_FINANCE"
MARKETSTACK_SOURCE = "MARKETSTACK"
MARKETSTACK_ENDPOINT = "https://api.marketstack.com/v2/eod"
SENTIMENT_MODEL_VERSION = "local-headline-lexicon-en-only-v2"
MAX_NEWS_ADJUSTMENT_PERCENT = 0.5
POSITIVE_WORDS = {
    "beat", "beats", "benefit", "bullish", "growth", "gain", "gains", "good",
    "improve", "improved", "increase", "increases", "launch", "outperform",
    "positive", "profit", "profits", "rise", "rises", "strong", "upgrade",
    "upgraded", "win", "wins",
}
NEGATIVE_WORDS = {
    "bad", "bearish", "cut", "cuts", "decline", "declines", "downgrade",
    "downgraded", "drop", "drops", "fall", "falls", "loss", "losses",
    "negative", "miss", "misses", "risk", "risks", "weak", "warning",
}

app = FastAPI(title="Boubourse market data")
_provider_lock = threading.Lock()
_request_lock = threading.Lock()
_last_request_started = 0.0
_cache: dict[str, tuple[float, dict[str, Any]]] = {}


class RateLimitedSession(curl_requests.Session):
    def request(self, method: str, url: str, *args: Any, **kwargs: Any) -> Any:
        global _last_request_started
        with _request_lock:
            delay = 1.0 - (time.monotonic() - _last_request_started)
            if delay > 0:
                time.sleep(delay)
            _last_request_started = time.monotonic()
            return super().request(method, url, *args, **kwargs)


_yahoo_session = RateLimitedSession()


def _cached_provider_call(
    key: str, ttl_seconds: int, operation: Callable[[], dict[str, Any]]
) -> dict[str, Any]:
    with _provider_lock:
        now = time.monotonic()
        cached = _cache.get(key)
        if cached and cached[0] > now:
            return deepcopy(cached[1])
        result = operation()
        if result.get("success") and result.get("bars") != []:
            _cache[key] = (time.monotonic() + ttl_seconds, deepcopy(result))
        return result


def _number(value: Any) -> float | None:
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    return number if math.isfinite(number) else None


def _sentiment_score(text: str) -> float:
    tokens = re.findall(r"[a-z]+", text.lower())
    if not tokens:
        return 0.0
    positive = sum(token in POSITIVE_WORDS for token in tokens)
    negative = sum(token in NEGATIVE_WORDS for token in tokens)
    return max(-1.0, min(1.0, (positive - negative) / math.sqrt(len(tokens))))


def _as_datetime(value: Any) -> datetime | None:
    if isinstance(value, (int, float)):
        return datetime.fromtimestamp(value, tz=timezone.utc)
    if not isinstance(value, str) or not value.strip():
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


def _is_in_news_window(published: datetime, after: datetime, before: datetime) -> bool:
    return after < published <= before


def _article_fields(item: dict[str, Any]) -> dict[str, Any] | None:
    content = item.get("content") if isinstance(item.get("content"), dict) else item
    title = content.get("title")
    if not isinstance(title, str) or not title.strip():
        return None

    provider = content.get("provider")
    provider = provider if isinstance(provider, dict) else {}
    canonical_url = content.get("canonicalUrl")
    canonical_url = canonical_url if isinstance(canonical_url, dict) else {}
    click_url = content.get("clickThroughUrl")
    click_url = click_url if isinstance(click_url, dict) else {}
    url = canonical_url.get("url") or click_url.get("url") or item.get("link")
    published = _as_datetime(
        content.get("pubDate")
        or content.get("publishedAt")
        or item.get("providerPublishTime")
    )
    if published is None:
        return None

    summary = content.get("summary") or item.get("summary")
    publisher = provider.get("displayName") or item.get("publisher")
    article_key = content.get("id") or item.get("uuid") or url
    if not article_key:
        article_key = f"{title.strip()}|{published.isoformat()}"
    return {
        "articleKey": str(article_key),
        "title": title.strip()[:500],
        "summary": summary[:4000] if isinstance(summary, str) else None,
        "publisher": str(publisher)[:200] if publisher else None,
        "url": url if isinstance(url, str) and urlparse(url).scheme in {"http", "https"} else None,
        "publishedAt": published.isoformat(),
        "source": YAHOO_SOURCE,
        "sentimentScore": _sentiment_score(f"{title} {summary or ''}"),
        "sentimentModelVersion": SENTIMENT_MODEL_VERSION,
    }


def _marketstack_ticker(symbol: str) -> str | None:
    try:
        mapping = json.loads(os.getenv("MARKETSTACK_SYMBOL_MAP", "{}"))
    except json.JSONDecodeError:
        return None
    ticker = mapping.get(symbol) if isinstance(mapping, dict) else None
    if not isinstance(ticker, str):
        return None
    ticker = ticker.strip()
    return ticker if re.fullmatch(r"[A-Za-z0-9._-]{1,32}", ticker) else None


def _marketstack_exchange(symbol: str) -> str | None:
    mapping = json.loads(os.getenv("MARKETSTACK_EXCHANGE_MAP") or "{}")
    if not isinstance(mapping, dict):
        raise ValueError("Format du mapping MIC invalide.")
    if symbol not in mapping:
        return None
    mic = mapping[symbol]
    if not isinstance(mic, str) or not re.fullmatch(r"[A-Za-z0-9]{4}", mic):
        raise ValueError("MIC invalide.")
    return mic.upper()


def _reserve_marketstack_request() -> tuple[bool, str]:
    try:
        limit = int(os.getenv("MARKETSTACK_MONTHLY_REQUEST_LIMIT", "0"))
    except ValueError:
        return False, "MARKETSTACK_MONTHLY_REQUEST_LIMIT doit être un entier configuré depuis le quota du compte."
    if limit <= 0:
        return False, "Quota désactivé : configurez MARKETSTACK_MONTHLY_REQUEST_LIMIT selon votre compte."

    database = os.getenv("MARKETSTACK_QUOTA_DB", "/data/marketstack_usage.sqlite3")
    month = datetime.now(timezone.utc).strftime("%Y-%m")
    try:
        os.makedirs(os.path.dirname(database) or ".", exist_ok=True)
        with closing(sqlite3.connect(database, timeout=10)) as connection:
            with connection:
                connection.execute(
                    "CREATE TABLE IF NOT EXISTS marketstack_monthly_usage "
                    "(month TEXT PRIMARY KEY, requests_used INTEGER NOT NULL)"
                )
                connection.execute("BEGIN IMMEDIATE")
                connection.execute(
                    "INSERT OR IGNORE INTO marketstack_monthly_usage(month, requests_used) VALUES (?, 0)",
                    (month,),
                )
                row = connection.execute(
                    "SELECT requests_used FROM marketstack_monthly_usage WHERE month = ?",
                    (month,),
                ).fetchone()
                used = int(row[0])
                if used >= limit:
                    return False, f"Quota Marketstack mensuel atteint ({used}/{limit} requêtes symbole)."
                connection.execute(
                    "UPDATE marketstack_monthly_usage SET requests_used = requests_used + 1 WHERE month = ?",
                    (month,),
                )
        return True, ""
    except sqlite3.Error:
        logger.exception("Impossible de réserver une requête Marketstack dans le compteur local.")
        return False, "Compteur de quota Marketstack indisponible; aucune requête envoyée."


def _marketstack_failure(
    symbol: str, message: str, *, rate_limited: bool = False, should_stop: bool = False
) -> dict[str, Any]:
    return {
        "success": False,
        "symbol": symbol,
        "source": MARKETSTACK_SOURCE,
        "message": message,
        "rateLimited": rate_limited,
        "shouldStop": should_stop,
        "bars": [],
    }


def _fetch_ohlcv_marketstack(
    symbol: str, marketstack_symbol: str, start: date, end: date
) -> dict[str, Any]:
    api_key = os.getenv("MARKETSTACK_API_KEY")
    if not api_key:
        return _marketstack_failure(
            symbol, "Clé MARKETSTACK_API_KEY absente côté serveur.", should_stop=True
        )
    exchange = _marketstack_exchange(symbol)
    reserved, quota_message = _reserve_marketstack_request()
    if not reserved:
        return _marketstack_failure(symbol, quota_message, should_stop=True)

    params = {
        "access_key": api_key,
        "symbols": marketstack_symbol,
        "date_from": start.isoformat(),
        "date_to": end.isoformat(),
        "limit": 1000,
        "sort": "ASC",
    }
    if exchange:
        params["exchange"] = exchange
    query = urlencode(params)
    request = Request(f"{MARKETSTACK_ENDPOINT}?{query}", headers={"Accept": "application/json"})
    global _last_request_started
    try:
        with _request_lock:
            delay = 1.0 - (time.monotonic() - _last_request_started)
            if delay > 0:
                time.sleep(delay)
            _last_request_started = time.monotonic()
            try:
                with urlopen(request, timeout=30) as response:
                    status = response.status
                    body = response.read()
            except HTTPError as exception:
                status = exception.code
                body = exception.read()
    except URLError:
        return _marketstack_failure(
            symbol, "Impossible de joindre l’API officielle Marketstack.", should_stop=True
        )
    except TimeoutError:
        return _marketstack_failure(
            symbol, "Délai dépassé lors de l’appel à Marketstack.", should_stop=True
        )

    try:
        payload = json.loads(body)
    except (json.JSONDecodeError, UnicodeDecodeError):
        return _marketstack_failure(
            symbol, f"Réponse Marketstack invalide (HTTP {status}); aucune donnée importée.",
            should_stop=True,
        )

    provider_error = payload.get("error") if isinstance(payload, dict) else None
    if status >= 400 or provider_error:
        code = provider_error.get("code") if isinstance(provider_error, dict) else None
        detail = provider_error.get("message") if isinstance(provider_error, dict) else None
        detail = str(detail or "erreur fournisseur").replace(api_key, "[masqué]")
        rate_limited = status == 429 or code in {
            "usage_limit_reached", "rate_limit_reached", "too_many_requests"
        }
        return _marketstack_failure(
            symbol,
            f"Marketstack a refusé la requête (HTTP {status}"
            f"{', ' + str(code).replace(api_key, '[masqué]') if code else ''}): {detail}",
            rate_limited=rate_limited,
            should_stop=True,
        )

    records = payload.get("data") if isinstance(payload, dict) else None
    if not isinstance(records, list):
        return _marketstack_failure(
            symbol, "Réponse Marketstack sans liste de données EOD.", should_stop=True
        )

    pagination = payload.get("pagination")
    total = pagination.get("total") if isinstance(pagination, dict) else None
    if (isinstance(total, int) and total > len(records)) or (total is None and len(records) >= 1000):
        return _marketstack_failure(
            symbol, "Tranche EOD tronquée par Marketstack; aucun cours partiel importé."
        )

    bars: list[dict[str, Any]] = []
    venues: set[str] = set()
    seen_dates: set[date] = set()
    for record in records:
        if not isinstance(record, dict):
            continue
        returned_symbol = record.get("symbol")
        if not isinstance(returned_symbol, str) or returned_symbol.upper() != marketstack_symbol.upper():
            continue
        raw_date = record.get("date")
        if not isinstance(raw_date, str):
            continue
        try:
            session_date = date.fromisoformat(raw_date[:10])
        except ValueError:
            continue
        if session_date < start or session_date > end:
            continue
        venue = record.get("exchange")
        if exchange and (not isinstance(venue, str) or venue.upper() != exchange):
            continue
        open_price = _number(record.get("open"))
        high_price = _number(record.get("high"))
        low_price = _number(record.get("low"))
        close_price = _number(record.get("close"))
        volume = _number(record.get("volume"))
        if (open_price is None or high_price is None or low_price is None or close_price is None
                or volume is None or min(open_price, high_price, low_price, close_price) <= 0 or volume < 0):
            return _marketstack_failure(
                symbol, f"Clôture OHLCV incomplète le {session_date}; tranche non importée."
            )
        if session_date in seen_dates:
            return _marketstack_failure(
                symbol, "Plusieurs clôtures pour une séance; vérifiez le MIC Marketstack configuré."
            )
        seen_dates.add(session_date)
        bars.append({
            "sessionDate": session_date.isoformat(),
            "open": open_price,
            "high": high_price,
            "low": low_price,
            "close": close_price,
            "volume": int(volume),
        })
        if isinstance(venue, str) and venue.strip():
            venues.add(venue.strip().upper())

    bars.sort(key=lambda bar: bar["sessionDate"])
    if len(venues) > 1:
        return _marketstack_failure(
            symbol, "Plusieurs places renvoyées; vérifiez le MIC Marketstack configuré."
        )
    if records and not bars:
        return _marketstack_failure(
            symbol,
            f"Aucune clôture Marketstack exploitable pour le symbole configuré "
            f"{marketstack_symbol} entre {start} et {end}; aucun cours de remplacement utilisé.",
        )
    venue_text = f", place(s) {', '.join(sorted(venues))}" if venues else ""
    return {
        "success": True,
        "symbol": symbol,
        "source": MARKETSTACK_SOURCE,
        "message": f"{len(bars)} séance(s) Marketstack reçue(s) pour {marketstack_symbol}"
        f"{venue_text} du {start} au {end}.",
        "retrievedAt": datetime.now(timezone.utc).isoformat(),
        "rateLimited": False,
        "shouldStop": False,
        "bars": bars,
    }


def _fetch_news(symbol: str, after: datetime, before: datetime) -> dict[str, Any]:
    raw_news = yf.Ticker(symbol, session=_yahoo_session).news
    if not isinstance(raw_news, list):
        raw_news = []
    articles = []
    for item in raw_news:
        if not isinstance(item, dict):
            continue
        article = _article_fields(item)
        published = _as_datetime(article["publishedAt"]) if article else None
        if article and published and _is_in_news_window(published, after, before):
            articles.append(article)
    articles.sort(key=lambda article: article["publishedAt"])
    return {
        "success": True,
        "symbol": symbol,
        "source": YAHOO_SOURCE,
        "message": (
            f"{len(articles)} article(s) Yahoo reçu(s) entre la clôture précédente et 08:00."
            if articles
            else "Aucun article Yahoo exploitable entre la clôture précédente et 08:00."
        ),
        "retrievedAt": datetime.now(timezone.utc).isoformat(),
        "articles": articles,
    }


def _validate_symbol(symbol: str) -> str | None:
    normalized = symbol.upper()
    return normalized if normalized in SYMBOLS else None


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok"}


@app.get("/symbols")
def symbols() -> dict[str, list[str]]:
    return {"symbols": sorted(SYMBOLS)}


@app.get("/ohlcv/{symbol}")
def ohlcv(symbol: str, start: date, end: date) -> dict[str, Any]:
    normalized = _validate_symbol(symbol)
    if normalized is None:
        return _marketstack_failure(
            symbol, f"Symbole non configuré: {symbol}. Aucun ticker de remplacement ne sera utilisé."
        )
    try:
        if end < start or (end - start).days >= 1000:
            return _marketstack_failure(
                normalized, "Période OHLCV invalide : 1 à 1 000 jours calendaires."
            )
        marketstack_symbol = _marketstack_ticker(normalized)
        if marketstack_symbol is None:
            return _marketstack_failure(
                normalized,
                f"Symbole Marketstack non configuré ou invalide pour {normalized}; "
                "aucun ticker Yahoo n’est supposé équivalent.",
            )
        try:
            exchange = _marketstack_exchange(normalized)
        except ValueError:
            return _marketstack_failure(
                normalized, f"MARKETSTACK_EXCHANGE_MAP invalide pour {normalized}; requête non envoyée."
            )
        return _cached_provider_call(
            f"marketstack-v2-eod:{normalized}:{marketstack_symbol}:{exchange}:{start.isoformat()}:{end.isoformat()}",
            900,
            lambda: _fetch_ohlcv_marketstack(
                normalized, marketstack_symbol, start, end
            ),
        )
    except Exception:
        logger.error("Échec du traitement OHLCV Marketstack pour %s.", normalized)
        return _marketstack_failure(
            normalized, "Erreur interne pendant le traitement Marketstack.", should_stop=True
        )


@app.get("/news/{symbol}")
def news(symbol: str, after: str, before: str) -> dict[str, Any]:
    normalized = _validate_symbol(symbol)
    if normalized is None:
        return {
            "success": False,
            "symbol": symbol,
            "source": YAHOO_SOURCE,
            "message": f"Symbole non configuré: {symbol}. Aucun ticker de remplacement ne sera utilisé.",
            "articles": [],
        }
    try:
        cutoff = _as_datetime(after)
        upper_cutoff = _as_datetime(before)
        if cutoff is None or upper_cutoff is None or upper_cutoff <= cutoff:
            return {
                "success": False,
                "symbol": normalized,
                "source": YAHOO_SOURCE,
                "message": "Fenêtre temporelle des actualités invalide.",
                "articles": [],
            }
        return _cached_provider_call(
            f"news:{normalized}:{cutoff.isoformat()}:{upper_cutoff.isoformat()}",
            300,
            lambda: _fetch_news(normalized, cutoff, upper_cutoff),
        )
    except Exception as exception:
        logger.exception("Échec yfinance news pour %s", normalized)
        return {
            "success": False,
            "symbol": normalized,
            "source": YAHOO_SOURCE,
            "message": f"Échec du fournisseur Yahoo/yfinance: {exception}",
            "articles": [],
        }
