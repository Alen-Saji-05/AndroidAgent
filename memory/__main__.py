"""Look at and manage long-term memory:  python -m memory <command>

  list                 recent runs
  facts                saved user facts
  set <key> <value>    save a fact, e.g. set "home" "12 Park Road"
  aliases              contact nicknames
  alias <word> <name>  "mom" means the contact named <name> (you set these; never guessed)
  delete-alias <word>  remove a nickname
  delete-run <id>      remove one run
  delete-fact <key>    remove one fact
  forget               erase everything (asks first unless --yes)
"""

from __future__ import annotations

import argparse
import time

from .store import DEFAULT_DB, MemoryStore


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="memory", description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--db", default=str(DEFAULT_DB), help="memory database file")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("list")
    sub.add_parser("facts")
    s = sub.add_parser("set"); s.add_argument("key"); s.add_argument("value")
    sub.add_parser("aliases")
    a = sub.add_parser("alias"); a.add_argument("word"); a.add_argument("name")
    da = sub.add_parser("delete-alias"); da.add_argument("word")
    d = sub.add_parser("delete-run"); d.add_argument("id", type=int)
    f = sub.add_parser("delete-fact"); f.add_argument("key")
    z = sub.add_parser("forget"); z.add_argument("--yes", action="store_true")
    args = ap.parse_args(argv)

    store = MemoryStore(args.db)
    try:
        if args.cmd == "list":
            runs = store.list_runs()
            for r in runs:
                when = time.strftime("%Y-%m-%d %H:%M", time.localtime(r.ts))
                print(f"{r.id:>4}  {when}  {r.outcome:<9} {r.goal}")
            if not runs:
                print("(no runs remembered)")
        elif args.cmd == "facts":
            facts = store.facts()
            for k, v in facts.items():
                print(f"{k} = {v}")
            if not facts:
                print("(no facts saved)")
        elif args.cmd == "set":
            store.set_fact(args.key, args.value)
            print("saved")
        elif args.cmd == "aliases":
            al = store.aliases()
            for k, v in al.items():
                print(f"{k} -> {v}")
            if not al:
                print("(no aliases saved)")
        elif args.cmd == "alias":
            store.set_alias(args.word, args.name)
            print("saved")
        elif args.cmd == "delete-alias":
            print("deleted" if store.delete_alias(args.word) else "no such alias")
        elif args.cmd == "delete-run":
            print("deleted" if store.delete_run(args.id) else "no such run")
        elif args.cmd == "delete-fact":
            print("deleted" if store.delete_fact(args.key) else "no such fact")
        elif args.cmd == "forget":
            if not args.yes and input("Erase ALL remembered runs and facts? [y/N] ").strip().lower() != "y":
                print("cancelled")
                return 1
            store.forget_all()
            print("erased")
    finally:
        store.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
