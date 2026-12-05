#!/usr/bin/env python3
"""Small standard-library HTTP load check. Only targets a local/demo deployment."""
import argparse
import concurrent.futures
import json
import secrets
import statistics
import time
import urllib.error
import urllib.request


def request(base, method, path, token=None, body=None, idempotency=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if idempotency:
        headers["Idempotency-Key"] = idempotency
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=30) as response:
            payload = json.loads(response.read()) if response.headers.get("Content-Type", "").startswith("application/json") else response.read().decode()
            return response.status, payload, (time.perf_counter() - started) * 1000
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode(errors="replace"), (time.perf_counter() - started) * 1000


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--requests", type=int, default=40)
    parser.add_argument("--amount-paise", type=int, default=1)
    args = parser.parse_args()
    if args.requests < 1 or args.amount_paise < 1:
        parser.error("requests and amount-paise must be positive")
    email = "load-" + secrets.token_hex(8) + "@example.test"
    code, user, _ = request(args.base_url, "POST", "/api/auth/register", body={
        "displayName": "Local Load Test", "email": email,
        "password": "local-load-test-password-42"})
    if code != 201:
        raise SystemExit(f"registration failed: HTTP {code}: {user}")
    token, source = user["accessToken"], user["walletId"]
    code, destination, _ = request(args.base_url, "POST", "/api/wallets", token)
    if code != 201:
        raise SystemExit(f"destination wallet failed: HTTP {code}: {destination}")
    destination = destination["id"]
    code, _, _ = request(args.base_url, "POST", f"/api/wallets/{source}/deposits", token,
                         {"amountPaise": args.requests * args.amount_paise}, "load-deposit-" + secrets.token_hex(8))
    if code != 200:
        raise SystemExit(f"deposit failed: HTTP {code}")

    def transfer(index):
        return request(args.base_url, "POST", "/api/wallets/transfers", token,
                       {"fromWalletId": source, "toWalletId": destination, "amountPaise": args.amount_paise},
                       f"load-transfer-{index}-{secrets.token_hex(4)}")

    started = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=min(args.requests, 32)) as pool:
        results = list(pool.map(transfer, range(args.requests)))
    elapsed = time.perf_counter() - started
    statuses = [item[0] for item in results]
    latencies = sorted(item[2] for item in results)
    _, source_balance, _ = request(args.base_url, "GET", f"/api/wallets/{source}", token)
    _, destination_balance, _ = request(args.base_url, "GET", f"/api/wallets/{destination}", token)
    total = source_balance["balancePaise"] + destination_balance["balancePaise"]
    expected = args.requests * args.amount_paise
    summary = {
        "requests": args.requests, "workers": min(args.requests, 32), "successes": statuses.count(200),
        "failures": len(statuses) - statuses.count(200), "elapsedSeconds": round(elapsed, 3),
        "throughputRequestsPerSecond": round(args.requests / elapsed, 2),
        "latencyMsP50": round(statistics.median(latencies), 2),
        "latencyMsP95": round(latencies[min(len(latencies) - 1, int(len(latencies) * .95))], 2),
        "totalBalancePaise": total, "expectedTotalPaise": expected,
        "financialInvariant": total == expected and statuses.count(200) == args.requests,
    }
    print(json.dumps(summary, indent=2))
    if not summary["financialInvariant"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
