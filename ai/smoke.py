"""Run against freshly started demo services or an isolated test database."""
import json
import os
from concurrent.futures import ThreadPoolExecutor

import httpx

BUSINESS = os.getenv("BUSINESS_URL", "http://127.0.0.1:8080")
AGENT = os.getenv("AGENT_URL", "http://127.0.0.1:8765")


def checked(response):
    if not response.is_success:
        raise AssertionError(f"{response.status_code}: {response.text}")
    return response


def ask(auth, order, question, opened):
    response = checked(httpx.post(
        AGENT + "/agent/ask", headers=auth, timeout=30,
        json={"order_id": order, "question": question, "opened": opened},
    ))
    frames = [frame.splitlines() for frame in response.text.strip().split("\n\n")]
    results = [json.loads(frame[1][6:]) for frame in frames if frame[0] == "event: result"]
    assert any(frame[0] == "event: progress" for frame in frames), response.text
    assert len(results) == 1, response.text
    return results[0]


def decide(auth, thread, approved=True):
    return checked(httpx.post(f"{AGENT}/agent/threads/{thread}/decision",
                              headers=auth, json={"approved": approved}, timeout=30)).json()


def main():
    token = checked(httpx.post(BUSINESS + "/api/demo-session")).json()["token"]
    auth = {"Authorization": "Bearer " + token}
    assert httpx.get(BUSINESS + "/api/orders/AC-1042",
                     headers={"Authorization": "Bearer invalid"}).status_code == 401
    orders = checked(httpx.get(BUSINESS + "/api/orders", headers=auth)).json()
    assert len(orders) >= 3 and orders[0]["policyVersion"] == "2026.09"

    blocked = ask(auth, "AC-1042", "耳机拆封了，帮我申请退货", True)
    assert not blocked["pending"] and not blocked["draft"]
    assert blocked["citations"] and all(p["version"] == "2026.09" for p in blocked["citations"])

    cancelled = ask(auth, "AC-1042", "未拆封耳机可以申请退货吗？", False)
    assert cancelled["pending"]
    assert decide(auth, cancelled["thread"], False)["sale"] is None

    draft = ask(auth, "AC-1018", "拆包查看过背包，七天内帮我申请退货", True)
    assert draft["pending"] and draft["draft"]
    assert all(p["version"] == "2026.06" and p["category"] in ("all", "bags") for p in draft["citations"])
    decision_url = f"{AGENT}/agent/threads/{draft['thread']}/decision"
    assert httpx.post(decision_url, headers={"Authorization": "Bearer invalid"},
                      json={"approved": True}).status_code == 401
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(lambda _: decide(auth, draft["thread"]), range(2)))
    assert results[0]["sale"] == results[1]["sale"] and results[0]["sale"]["state"] == "SUBMITTED", results
    with ThreadPoolExecutor(max_workers=2) as pool:
        responses = list(pool.map(lambda _: checked(httpx.post(BUSINESS + "/api/after-sales",
                                headers=auth, json=draft["draft"])).json(), range(2)))
    assert all(sale["id"] == results[0]["sale"]["id"] for sale in responses)
    listed = checked(httpx.get(BUSINESS + "/api/after-sales", headers=auth)).json()
    assert sum(sale["orderId"] == "AC-1018" for sale in listed) == 1
    print("PASS: policy versions, blocked return, cancellation, JWT, confirmation, concurrent replay, status")


if __name__ == "__main__":
    main()
