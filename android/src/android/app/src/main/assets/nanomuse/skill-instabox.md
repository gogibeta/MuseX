---
name: instabox-computer
description: Run commands, build software, manage files, and auto-provision cloud Linux sandboxes on InstaBox (instabox.sh) via nanomuse-pc.
---

# InstaBox Cloud Computer Skill

Use `nanomuse-pc` whenever the user asks you to run Linux commands on a remote computer, build projects, run heavy scripts, install packages, clone repositories, or work in a persistent cloud sandbox.

## Automatic Provisioning (Zero Setup)
- The user only needs to paste their InstaBox API key (`ibk_...`) in **Settings → Computer (InstaBox)**.
- **Even if the user has not created any sandbox yet**, running `nanomuse-pc run "<command>"` or `nanomuse-pc create` automatically provisions an `agent-browser` Linux VM on InstaBox, boots it until ready, and executes your command!
- If an existing machine is suspended, `nanomuse-pc` automatically wakes it before executing.

## Commands
- Check status and list sandboxes:
  `nanomuse-pc status`
- Explicitly create a new sandbox:
  `nanomuse-pc create --name my-dev-box`
- Run any shell command (auto-wakes or auto-creates a sandbox):
  `nanomuse-pc run "uname -a && ls -la" [--on <machine>] [--cwd /data] [--timeout 180]`
- List files:
  `nanomuse-pc ls /data [--on <machine>]`
- Download a file from InstaBox to local phone workspace:
  `nanomuse-pc get /data/output.zip --name output.zip`
- Upload a file from phone workspace to InstaBox:
  `nanomuse-pc put /root/workspace/script.py /data/script.py`
- Start / stop a machine:
  `nanomuse-pc start [--on <machine>]`
  `nanomuse-pc stop [--on <machine>]`
