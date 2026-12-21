# P061 report · round process setup

Done in pull request #109 together with P060, merged into `next` (merge commit `d971b63`). The round PR from `next`
into `main` is still to come. `next` will be level with `main` after it.

## Done

- `next` was made from `main` (`e1eeafd`) and pushed.
- `.github/workflows/ci.yml`: a comment at `on:` says `next` is never a push trigger. Triggers are unchanged.
- `docs/process/ROUND-MERGE.md`: the commands for a round reaching `main` and for bringing `next` level afterwards,
  with no force-push.
- `CLAUDE.md` and `README.md`:
  - local snapshot builds while work is open, released versions for anything merged to an app's main;
  - the `next` branch rule;
  - a Maven folder per worktree.

## Proofs

- A push to `next` starts no CI run. The merge of #109 pushed `d971b63` to `next`, and `gh run list --branch next`
  lists no run.
- Every PR runs `verify`: #109 into `next` ran it (run 50672716899).
- The round PR into `main` and `next` level with `main` are still to do, at the round's end.

## The last 5 PR `verify` runs

The second column is the time of the run's steps; the third is the step `mvn -B verify`.

| Run | Steps | `mvn -B verify` |
|---|---|---|
| 50672716899 | 378 s | 369 s |
| 49248183472 | 415 s | 407 s |
| 47783517079 | 393 s | 387 s |
| 45878349136 | 66 s | docs-only run; the documentation tests take 61 s |
| 45877191646 | 497 s | 489 s |

The Maven build is almost the whole run, and it is one step. No other phase takes half the run. To speed it up, the
Maven step would have to be split by module, which this task does not do.

## `git worktree prune`

Nothing removed; the dry run listed no stale worktree.

No other product's name or behaviour in code.
