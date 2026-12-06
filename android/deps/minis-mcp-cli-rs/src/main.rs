use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::env;
use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::time::Duration;

const DEFAULT_CONFIG_PATH: &str = "/var/minis/mcp-servers/servers.json";

fn config_path() -> PathBuf {
    env::var("MINIS_MCP_CONFIG")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from(DEFAULT_CONFIG_PATH))
}

fn load_servers() -> Map<String, Value> {
    let path = config_path();
    let raw = match fs::read_to_string(&path) {
        Ok(s) => s,
        Err(_) => return Map::new(),
    };
    let parsed: Value = match serde_json::from_str(&raw) {
        Ok(v) => v,
        Err(_) => return Map::new(),
    };
    parsed
        .get("mcpServers")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default()
}

fn save_servers(servers: &Map<String, Value>) -> Result<(), String> {
    let path = config_path();
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("mkdir failed: {e}"))?;
    }
    let root = json!({ "mcpServers": Value::Object(servers.clone()) });
    let text = serde_json::to_string_pretty(&root).map_err(|e| e.to_string())?;
    fs::write(&path, format!("{text}\n")).map_err(|e| format!("write failed: {e}"))
}

fn expand_env_placeholders(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let bytes = input.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if i + 1 < bytes.len() && bytes[i] == b'$' && bytes[i + 1] == b'$' {
            let start = i + 2;
            let mut end = start;
            while end < bytes.len()
                && (bytes[end].is_ascii_alphanumeric() || bytes[end] == b'_')
            {
                end += 1;
            }
            if end > start {
                let var_name = &input[start..end];
                if let Ok(val) = env::var(var_name) {
                    out.push_str(&val);
                } else {
                    out.push_str(&input[i..end]);
                }
                i = end;
                continue;
            }
        }
        out.push(bytes[i] as char);
        i += 1;
    }
    out
}

fn rpc_http(
    url: &str,
    headers: &HashMap<String, String>,
    method: &str,
    params: Value,
) -> Result<Value, String> {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(15))
        .timeout_read(Duration::from_secs(60))
        .build();

    let mut init_req = agent
        .post(url)
        .set("Content-Type", "application/json")
        .set("Accept", "application/json, text/event-stream");
    for (k, v) in headers {
        init_req = init_req.set(k, &expand_env_placeholders(v));
    }

    let init_payload = json!({
        "jsonrpc": "2.0",
        "id": 1,
        "method": "initialize",
        "params": {
            "protocolVersion": "2024-11-05",
            "capabilities": {},
            "clientInfo": { "name": "nanomuse-mcp-rs", "version": "0.1.0" }
        }
    });

    let session_id = match init_req.send_json(init_payload) {
        Ok(resp) => resp.header("mcp-session-id").map(|s| s.to_string()),
        Err(_) => None,
    };

    let mut req = agent
        .post(url)
        .set("Content-Type", "application/json")
        .set("Accept", "application/json, text/event-stream");
    for (k, v) in headers {
        req = req.set(k, &expand_env_placeholders(v));
    }
    if let Some(sid) = session_id {
        req = req.set("mcp-session-id", &sid);
    }

    let payload = json!({
        "jsonrpc": "2.0",
        "id": 2,
        "method": method,
        "params": params
    });

    let resp = req
        .send_json(payload)
        .map_err(|e| format!("HTTP MCP request failed: {e}"))?;
    let body = resp
        .into_string()
        .map_err(|e| format!("Failed reading MCP HTTP body: {e}"))?;

    parse_json_or_sse(&body)
}

fn parse_json_or_sse(body: &str) -> Result<Value, String> {
    let trimmed = body.trim();
    if trimmed.starts_with('{') {
        let v: Value = serde_json::from_str(trimmed).map_err(|e| e.to_string())?;
        return extract_rpc_result(v);
    }
    // Parse SSE data lines
    let mut last_json: Option<Value> = None;
    for line in trimmed.lines() {
        if let Some(rest) = line.strip_prefix("data:") {
            let data = rest.trim();
            if let Ok(v) = serde_json::from_str::<Value>(data) {
                last_json = Some(v);
            }
        }
    }
    match last_json {
        Some(v) => extract_rpc_result(v),
        None => Err(format!("Unexpected MCP response: {}", &trimmed[..trimmed.len().min(200)])),
    }
}

fn extract_rpc_result(v: Value) -> Result<Value, String> {
    if let Some(err) = v.get("error") {
        return Err(format!("MCP error: {err}"));
    }
    Ok(v.get("result").cloned().unwrap_or(v))
}

fn rpc_stdio(
    cmd: &str,
    args: &[String],
    envs: &HashMap<String, String>,
    method: &str,
    params: Value,
) -> Result<Value, String> {
    let mut child_cmd = Command::new(cmd);
    child_cmd
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    for (k, v) in envs {
        child_cmd.env(k, expand_env_placeholders(v));
    }

    let mut child = child_cmd
        .spawn()
        .map_err(|e| format!("Failed spawning MCP server '{cmd}': {e}"))?;

    let mut stdin = child.stdin.take().ok_or("Missing child stdin")?;
    let stdout = child.stdout.take().ok_or("Missing child stdout")?;
    let mut reader = BufReader::new(stdout);

    let init = json!({
        "jsonrpc": "2.0",
        "id": 1,
        "method": "initialize",
        "params": {
            "protocolVersion": "2024-11-05",
            "capabilities": {},
            "clientInfo": { "name": "nanomuse-mcp-rs", "version": "0.1.0" }
        }
    });
    writeln!(stdin, "{}", init).map_err(|e| e.to_string())?;
    let mut line = String::new();
    let _ = reader.read_line(&mut line);

    let notif = json!({
        "jsonrpc": "2.0",
        "method": "notifications/initialized",
        "params": {}
    });
    writeln!(stdin, "{}", notif).map_err(|e| e.to_string())?;

    let req = json!({
        "jsonrpc": "2.0",
        "id": 2,
        "method": method,
        "params": params
    });
    writeln!(stdin, "{}", req).map_err(|e| e.to_string())?;
    let _ = stdin.flush();

    let mut result_val: Option<Value> = None;
    for _ in 0..32 {
        line.clear();
        let n = reader.read_line(&mut line).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        if let Ok(v) = serde_json::from_str::<Value>(line.trim()) {
            if v.get("id").and_then(|id| id.as_i64()) == Some(2) {
                result_val = Some(v);
                break;
            }
        }
    }
    let _ = child.kill();
    let _ = child.wait();

    match result_val {
        Some(v) => extract_rpc_result(v),
        None => Err("No JSON-RPC response from stdio MCP server".to_string()),
    }
}

fn call_server(cfg: &Value, method: &str, params: Value) -> Result<Value, String> {
    if let Some(url) = cfg.get("url").and_then(|u| u.as_str()) {
        let mut headers = HashMap::new();
        if let Some(hobj) = cfg.get("headers").and_then(|h| h.as_object()) {
            for (k, v) in hobj {
                if let Some(s) = v.as_str() {
                    headers.insert(k.clone(), s.to_string());
                }
            }
        }
        let expanded_url = expand_env_placeholders(url);
        return rpc_http(&expanded_url, &headers, method, params);
    }

    if let Some(cmd) = cfg.get("command").and_then(|c| c.as_str()) {
        let args: Vec<String> = cfg
            .get("args")
            .and_then(|a| a.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|v| v.as_str().map(expand_env_placeholders))
                    .collect()
            })
            .unwrap_or_default();
        let mut envs = HashMap::new();
        if let Some(eobj) = cfg.get("env").and_then(|e| e.as_object()) {
            for (k, v) in eobj {
                if let Some(s) = v.as_str() {
                    envs.insert(k.clone(), s.to_string());
                }
            }
        }
        return rpc_stdio(cmd, &args, &envs, method, params);
    }

    Err("Server config must specify either 'url' or 'command'".to_string())
}

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 2 {
        println!(
            "{}",
            json!({
                "name": "minis-mcp-cli-rs",
                "usage": "minis-mcp-cli [list|tools <server>|call <server> <tool> [json]|remove <server>]"
            })
        );
        return;
    }

    let sub = args[1].as_str();
    let res: Result<Value, String> = match sub {
        "list" => {
            let servers = load_servers();
            let list: Vec<Value> = servers
                .iter()
                .map(|(name, cfg)| {
                    json!({
                        "name": name,
                        "transport": if cfg.get("url").is_some() { "http" } else { "stdio" },
                        "url": cfg.get("url"),
                        "command": cfg.get("command")
                    })
                })
                .collect();
            Ok(json!({ "servers": list }))
        }
        "tools" => {
            if args.len() < 3 {
                Err("Usage: minis-mcp-cli tools <server>".to_string())
            } else {
                let servers = load_servers();
                match servers.get(&args[2]) {
                    Some(cfg) => call_server(cfg, "tools/list", json!({})),
                    None => Err(format!("MCP server '{}' not found", args[2])),
                }
            }
        }
        "call" => {
            if args.len() < 4 {
                Err("Usage: minis-mcp-cli call <server> <tool> [json-args]".to_string())
            } else {
                let servers = load_servers();
                match servers.get(&args[2]) {
                    Some(cfg) => {
                        let tool_args: Value = if args.len() >= 5 {
                            serde_json::from_str(&args[4])
                                .map_err(|e| format!("Invalid JSON args: {e}"))
                                .unwrap_or_else(|_| json!({}))
                        } else {
                            json!({})
                        };
                        call_server(
                            cfg,
                            "tools/call",
                            json!({ "name": args[3], "arguments": tool_args }),
                        )
                    }
                    None => Err(format!("MCP server '{}' not found", args[2])),
                }
            }
        }
        "remove" | "rm" => {
            if args.len() < 3 {
                Err("Usage: minis-mcp-cli remove <server>".to_string())
            } else {
                let mut servers = load_servers();
                let removed = servers.remove(&args[2]).is_some();
                save_servers(&servers).map(|_| json!({ "removed": removed, "name": args[2] }))
            }
        }
        _ => {
            // Exit code 64 signals the shell wrapper to fall back to Python for exotic subcommands
            std::process::exit(64);
        }
    };

    match res {
        Ok(v) => println!("{}", serde_json::to_string(&v).unwrap_or_else(|_| "{}".to_string())),
        Err(e) => {
            eprintln!("{}", json!({ "error": e }));
            std::process::exit(1);
        }
    }
}
