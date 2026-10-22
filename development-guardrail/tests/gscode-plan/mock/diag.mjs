// TEMP diagnostics shared by the MCP server and the local planning daemon: stderr + .gscode-debug/mcp-apps.log, never stdout
// (stdout is JSON-RPC). Callers log summaries only; anything token-shaped is masked again before a line is written.
import { appendFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const here=path.dirname(fileURLToPath(import.meta.url));
const LOG_DIR=path.resolve(here,'../.gscode-debug'),LOG_FILE=path.join(LOG_DIR,'mcp-apps.log');

export function redact(text){
 return text
  .replace(/([#?&]token=)[^\s"'&]+/gi,'$1***')
  .replace(/(Bearer\s+)[^\s"']+/gi,'$1***')
  .replace(/("(?:token|admin_token|token_sha256|authorization)"\s*:\s*")[^"]*/gi,'$1***');
}

// source=host unless a hand-made test client sets GSCODE_DIAG_SOURCE (e.g. =test); client= is set by the caller.
export function createDiag(source){
 let client='(before initialize)',logFileOk=true;
 try{mkdirSync(LOG_DIR,{recursive:true});}catch(e){logFileOk=false;process.stderr.write(`[gscode-diag] log dir unavailable ${JSON.stringify(String(e?.message||e))}\n`);}
 const diag=(event,data={})=>{
  const line=redact(`[gscode-diag] ${new Date().toISOString()} source=${source} client=${JSON.stringify(client)} ${event} ${JSON.stringify(data)}\n`);
  try{process.stderr.write(line);}catch{}
  if(!logFileOk)return;
  try{appendFileSync(LOG_FILE,line);}catch(e){logFileOk=false;try{process.stderr.write(`[gscode-diag] log file write failed ${JSON.stringify(String(e?.message||e))}\n`);}catch{}}
 };
 diag.setClient=(name)=>{client=name;};
 return diag;
}
