---
name: instabox-computer
description: Run commands, build software, manage files, and auto-provision cloud Linux sandboxes on InstaBox (instabox.sh).
---

# InstaBox Cloud Computer Skill

Use InstaBox (`instabox.sh`) whenever you need a full remote Linux sandbox to build projects, install packages, run scripts, or execute heavy workloads.

- Paste your InstaBox API key (`ibk_...`) in Settings → Computer (InstaBox) or set `INSTABOX_API_KEY`.
- If no sandbox exists yet, auto-provisioning automatically creates and boots an `agent-browser` Linux VM on the first command.
- Suspended sandboxes are automatically woken before executing commands.
