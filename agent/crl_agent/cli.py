import argparse
import os
import sys
from pathlib import Path

from dotenv import load_dotenv

from .http_client import AllowlistedClient
from .runner import BreachAgent


def main(argv=None):
    parser = argparse.ArgumentParser(prog="crl_agent")
    sub = parser.add_subparsers(dest="command", required=True)
    run = sub.add_parser("run")
    run.add_argument("--as-of", required=True)
    run.add_argument("--book", required=True)
    run.add_argument("--dry-run", action="store_true")
    run.add_argument("--max-breaches", type=int)
    args = parser.parse_args(argv)

    repo = Path(__file__).resolve().parents[2]
    load_dotenv(repo / ".env")
    base_url = os.getenv("CRL_BASE_URL") or "http://localhost:8080"
    model = os.getenv("CRL_AGENT_MODEL") or "claude-haiku-5-5"
    token = os.getenv("CRL_AGENT_TOKEN")
    api_key = os.getenv("ANTHROPIC_API_KEY")
    if not api_key:
        parser.error("ANTHROPIC_API_KEY is required for both live and dry-run mode")
    if not token:
        parser.error("CRL_AGENT_TOKEN is required for var-run preflight")

    try:
        import anthropic
    except ImportError:
        parser.error("install agent/requirements.txt first")
    service = AllowlistedClient(base_url, token=token)
    llm = anthropic.Anthropic(api_key=api_key, timeout=30.0)
    agent = BreachAgent(service, llm, model=model, dry_run=args.dry_run, max_breaches=args.max_breaches)
    try:
        agent.run(args.as_of, args.book)
    except Exception as exc:
        print(f"preflight failed: {type(exc).__name__}", file=sys.stderr)
        return 2
    finally:
        service.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
