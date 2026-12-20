# How a round reaches main

A round is one release's worth of work. It is collected on `next` and goes to `main` in one pull request.

**Rules**

- `next` is never force-pushed. Nothing reaches `main` except by a pull request with green `verify`.
- A push to `next` starts no CI run. Each item's pull request into `next` runs `verify`, and so does the round's pull request
  into `main`.
- A tag or a release only on the owner's word. Tags are never moved.

## 1. An item into next

```
git fetch origin
git switch --no-track -c <item branch> origin/next
#   … work, commit, the tests of the changed modules …
git fetch origin && git merge origin/next
git push -u origin <item branch>
gh pr create --base next --head <item branch>
gh pr checks <n> --watch --fail-fast && gh pr merge <n> --merge --match-head-commit <reviewed commit>
```

`--match-head-commit` refuses the merge when something was pushed after the review. Merge commits (`--merge`, the same as
`git merge --no-ff`) keep each item in one piece and keep the history of moved files.

## 2. The round into main

```
git fetch origin
git switch next && git merge --ff-only origin/next
git merge origin/main                  # only if main moved; push the result before opening the pull request
gh pr create --base main --head next
gh pr checks <n> --watch --fail-fast && gh pr merge <n> --merge --match-head-commit <commit that went green>
```

Never `--delete-branch` here: `next` stays. Never `--rebase` or `--squash`: `main` would get other commits than `next`, and
step 3 would need a force-push.

## 3. next level with main again, after the release

```
git fetch origin
git switch next && git merge --ff-only origin/main && git push origin next
```

If `--ff-only` refuses, new work is already on `next`: use `git merge origin/main` instead. Never force.

## An app that needs work from next before the release

Build the snapshot into the session's own Maven folder, never into the shared `~/.m2`, and build the app with the same folder:

```
mvn -B install -DskipTests "-Dmaven.repo.local=<shared folder>/m2-<worktree>"
```

The app's branch names the snapshot version only while its work is open. Before it is merged to the app's `main`, it names a
released version.
