import json
import os
import unittest
from datetime import date, datetime, timezone
from io import BytesIO
import tempfile
from unittest.mock import MagicMock, Mock, patch
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlparse

from main import (
    SENTIMENT_MODEL_VERSION,
    SYMBOLS,
    _article_fields,
    _cached_provider_call,
    _fetch_ohlcv_marketstack,
    _is_in_news_window,
    _marketstack_ticker,
    _reserve_marketstack_request,
    ohlcv,
    _sentiment_score,
)


class MarketDataTests(unittest.TestCase):
    def test_candidate_symbols_are_explicit_and_unique(self):
        self.assertEqual(len(SYMBOLS), 20)
        self.assertEqual(
            SYMBOLS,
            {
                "ASML.AS", "SAP.DE", "SIE.DE", "MC.PA", "OR.PA", "TTE.PA",
                "SU.PA", "SAN.PA", "AIR.PA", "RMS.PA", "NESN.SW", "AZN.L",
                "EXSA.DE", "EUNK.DE", "EXS1.DE", "MEUD.PA", "EXV1.DE",
                "EXV3.DE", "EXV4.DE", "EXV6.DE",
            },
        )

    def test_lexicon_sentiment_is_bounded_and_directional(self):
        self.assertGreater(_sentiment_score("strong growth beats expectations"), 0)
        self.assertLess(_sentiment_score("profit warning and downgrade"), 0)
        self.assertEqual(_sentiment_score("company reports results"), 0)
        self.assertLessEqual(abs(_sentiment_score("upgrade " * 100)), 1)
        self.assertIn("en-only", SENTIMENT_MODEL_VERSION)

    def test_news_window_excludes_previous_close_and_includes_exact_morning_cutoff(self):
        after = datetime(2026, 12, 9, 17, 0, tzinfo=timezone.utc)
        before = datetime(2026, 12, 10, 7, 0, tzinfo=timezone.utc)

        self.assertFalse(_is_in_news_window(after, after, before))
        self.assertTrue(_is_in_news_window(
            datetime(2026, 12, 10, 6, 59, tzinfo=timezone.utc), after, before
        ))
        self.assertTrue(_is_in_news_window(before, after, before))
        self.assertFalse(_is_in_news_window(
            datetime(2026, 12, 10, 7, 1, tzinfo=timezone.utc), after, before
        ))

    def test_marketstack_symbol_mapping_is_explicit_and_never_guessed(self):
        with patch.dict(os.environ, {"MARKETSTACK_SYMBOL_MAP": '{"ASML.AS":"ASML.XAMS"}'}):
            self.assertEqual(_marketstack_ticker("ASML.AS"), "ASML.XAMS")
            self.assertIsNone(_marketstack_ticker("SAP.DE"))

    def test_marketstack_fetch_uses_explicit_symbol_and_returns_actual_exchange(self):
        payload = {"data": [{
            "symbol": "ASML.XAMS", "exchange": "XAMS",
            "date": "2026-12-09T00:00:00+0000",
            "open": 100, "high": 102, "low": 99, "close": 101, "volume": 1000,
        }]}
        response = MagicMock(status=200)
        response.__enter__.return_value = response
        response.read.return_value = json.dumps(payload).encode()
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {
            "MARKETSTACK_API_KEY": "test-secret",
            "MARKETSTACK_MONTHLY_REQUEST_LIMIT": "5",
            "MARKETSTACK_QUOTA_DB": os.path.join(directory, "usage.sqlite3"),
            "MARKETSTACK_EXCHANGE_MAP": '{"ASML.AS":"XAMS"}',
        }), patch("main.urlopen", return_value=response) as urlopen:
            result = _fetch_ohlcv_marketstack(
                "ASML.AS", "ASML.XAMS", date(2026, 12, 9), date(2026, 12, 9)
            )

        request = urlopen.call_args.args[0]
        params = parse_qs(urlparse(request.full_url).query)
        self.assertEqual(request.full_url.split("?")[0], "https://api.marketstack.com/v2/eod")
        self.assertEqual(params["symbols"], ["ASML.XAMS"])
        self.assertEqual(params["exchange"], ["XAMS"])
        self.assertEqual(params["date_from"], ["2026-12-09"])
        self.assertEqual(params["date_to"], ["2026-12-09"])
        self.assertEqual(result["source"], "MARKETSTACK")
        self.assertIn("XAMS", result["message"])
        self.assertNotIn("test-secret", json.dumps(result))
        self.assertEqual(result["bars"][0]["close"], 101.0)

    def test_marketstack_rate_limit_stops_without_retrying_or_leaking_key(self):
        error = HTTPError(
            "https://api.marketstack.com/v2/eod", 429, "Too Many Requests", {},
            BytesIO(b'{"error":{"code":"usage_limit_reached","message":"quota exceeded"}}'),
        )
        with patch.dict(os.environ, {"MARKETSTACK_API_KEY": "test-secret"}), \
                patch("main._reserve_marketstack_request", return_value=(True, "")), \
                patch("main.urlopen", side_effect=error) as urlopen:
            result = _fetch_ohlcv_marketstack(
                "ASML.AS", "ASML.XAMS", date(2026, 12, 9), date(2026, 12, 9)
            )

        self.assertFalse(result["success"])
        self.assertTrue(result["rateLimited"])
        self.assertTrue(result["shouldStop"])
        self.assertNotIn("test-secret", json.dumps(result))
        urlopen.assert_called_once()

    def test_marketstack_api_error_stops_before_another_symbol_request(self):
        error = HTTPError(
            "https://api.marketstack.com/v2/eod", 401, "Unauthorized", {},
            BytesIO(b'{"error":{"code":"invalid_access_key","message":"invalid key"}}'),
        )
        with patch.dict(os.environ, {"MARKETSTACK_API_KEY": "test-secret"}), \
                patch("main._reserve_marketstack_request", return_value=(True, "")), \
                patch("main.urlopen", side_effect=error) as urlopen:
            result = _fetch_ohlcv_marketstack(
                "ASML.AS", "ASML.XAMS", date(2026, 12, 9), date(2026, 12, 9)
            )

        self.assertFalse(result["success"])
        self.assertTrue(result["shouldStop"])
        self.assertFalse(result["rateLimited"])
        self.assertNotIn("test-secret", json.dumps(result))
        urlopen.assert_called_once()

    def test_monthly_quota_is_persisted_and_blocks_the_next_symbol_request(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {
            "MARKETSTACK_MONTHLY_REQUEST_LIMIT": "1",
            "MARKETSTACK_QUOTA_DB": os.path.join(directory, "usage.sqlite3"),
        }):
            self.assertEqual(_reserve_marketstack_request(), (True, ""))
            allowed, message = _reserve_marketstack_request()

        self.assertFalse(allowed)
        self.assertIn("1/1", message)

    def test_missing_marketstack_key_prevents_network_calls(self):
        with patch.dict(os.environ, {}, clear=True), \
                patch("main.urlopen") as urlopen:
            result = _fetch_ohlcv_marketstack(
                "ASML.AS", "ASML.XAMS", date(2026, 12, 9), date(2026, 12, 9)
            )

        self.assertFalse(result["success"])
        self.assertTrue(result["shouldStop"])
        self.assertIn("MARKETSTACK_API_KEY", result["message"])
        urlopen.assert_not_called()

    def test_ohlcv_route_does_not_infer_a_marketstack_ticker(self):
        with patch.dict(os.environ, {"MARKETSTACK_SYMBOL_MAP": "{}"}), \
                patch("main._fetch_ohlcv_marketstack") as fetch:
            result = ohlcv("ASML.AS", date(2026, 12, 9), date(2026, 12, 9))

        self.assertFalse(result["success"])
        self.assertIn("aucun ticker Yahoo", result["message"])
        self.assertEqual(result["source"], "MARKETSTACK")
        fetch.assert_not_called()

    def test_marketstack_empty_range_is_not_confused_with_a_truncated_response(self):
        response = MagicMock(status=200)
        response.__enter__.return_value = response
        response.read.side_effect = [
            b'{"pagination":{"total":0},"data":[]}',
            b'{"pagination":{"total":1001},"data":[]}',
        ]
        with patch.dict(os.environ, {"MARKETSTACK_API_KEY": "test-secret"}), \
                patch("main._reserve_marketstack_request", return_value=(True, "")), \
                patch("main.urlopen", return_value=response):
            date_requested = date(2026, 12, 9)
            empty = _fetch_ohlcv_marketstack("ASML.AS", "ASML", date_requested, date_requested)
            partial = _fetch_ohlcv_marketstack("ASML.AS", "ASML", date_requested, date_requested)

        self.assertTrue(empty["success"])
        self.assertEqual(empty["bars"], [])
        self.assertFalse(partial["success"])
        self.assertIn("tronquée", partial["message"])

    def test_ohlcv_rejects_an_oversized_range_before_consuming_quota(self):
        with patch("main._fetch_ohlcv_marketstack") as fetch:
            result = ohlcv("ASML.AS", date(2020, 1, 1), date(2026, 12, 9))
        self.assertFalse(result["success"])
        fetch.assert_not_called()

    def test_invalid_exchange_is_reported_without_consuming_quota(self):
        with patch.dict(os.environ, {
            "MARKETSTACK_SYMBOL_MAP": '{"ASML.AS":"ASML"}',
            "MARKETSTACK_EXCHANGE_MAP": '{"ASML.AS":"invalid"}',
        }), patch("main._fetch_ohlcv_marketstack") as fetch:
            result = ohlcv("ASML.AS", date(2026, 12, 9), date(2026, 12, 9))
        self.assertFalse(result["success"])
        self.assertIn("MARKETSTACK_EXCHANGE_MAP", result["message"])
        fetch.assert_not_called()

    def test_an_empty_marketstack_response_can_be_retried_before_cache_expiry(self):
        fetch = Mock(side_effect=[
            {"success": True, "bars": []},
            {"success": True, "bars": [{"close": 102}]},
        ])
        self.assertEqual(_cached_provider_call("test-empty", 900, fetch)["bars"], [])
        self.assertEqual(_cached_provider_call("test-empty", 900, fetch)["bars"], [{"close": 102}])
        self.assertEqual(fetch.call_count, 2)

    def test_yahoo_news_metadata_is_normalized_without_article_text_calls(self):
        article = _article_fields({
            "content": {
                "id": "article-1",
                "title": "Company reports strong growth",
                "summary": "Revenue beats estimates.",
                "pubDate": "2026-12-09T06:30:00Z",
                "provider": {"displayName": "Yahoo Finance"},
                "canonicalUrl": {"url": "https://finance.yahoo.com/news/article"},
            },
        })
        self.assertIsNotNone(article)
        assert article is not None
        self.assertEqual(article["source"], "YAHOO_FINANCE")
        self.assertEqual(article["articleKey"], "article-1")
        self.assertEqual(article["sentimentModelVersion"], SENTIMENT_MODEL_VERSION)
        self.assertGreater(article["sentimentScore"], 0)
        self.assertEqual(
            datetime.fromisoformat(article["publishedAt"]),
            datetime(2026, 12, 9, 6, 30, tzinfo=timezone.utc),
        )


if __name__ == "__main__":
    unittest.main()
