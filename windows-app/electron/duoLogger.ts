import fs from 'fs';
import os from 'os';
import path from 'path';

export type LogLevel = 'info' | 'warn' | 'error' | 'debug';
export type LogCategory = 'audio' | 'video' | 'control' | 'project' | 'files' | 'network' | 'system';

export interface DuoLogEntry {
  id: number;
  ts: number;
  level: LogLevel;
  category: LogCategory;
  source: 'main' | 'renderer' | 'peer';
  message: string;
  data?: Record<string, unknown>;
}

const MAX_BUFFER = 1500;
const MAX_FILE_BYTES = 2 * 1024 * 1024;

class DuoLogger {
  private entries: DuoLogEntry[] = [];
  private nextId = 1;
  private listeners = new Set<(entry: DuoLogEntry) => void>();
  private logFilePath: string;

  constructor() {
    const dir = path.join(os.homedir(), '.duo-logs');
    try {
      fs.mkdirSync(dir, { recursive: true });
    } catch {
      // ignore
    }
    this.logFilePath = path.join(dir, 'duo-windows.log');
  }

  public log(
    level: LogLevel,
    category: LogCategory,
    message: string,
    data?: Record<string, unknown>,
    source: 'main' | 'renderer' | 'peer' = 'main'
  ): DuoLogEntry {
    const entry: DuoLogEntry = {
      id: this.nextId++,
      ts: Date.now(),
      level,
      category,
      source,
      message,
      ...(data && Object.keys(data).length > 0 ? { data } : {}),
    };
    this.entries.push(entry);
    if (this.entries.length > MAX_BUFFER) {
      this.entries.splice(0, this.entries.length - MAX_BUFFER);
    }

    for (const fn of this.listeners) {
      try {
        fn(entry);
      } catch {
        // ignore listener error
      }
    }

    try {
      if (fs.existsSync(this.logFilePath) && fs.statSync(this.logFilePath).size > MAX_FILE_BYTES) {
        fs.writeFileSync(this.logFilePath, '', 'utf8');
      }
      fs.appendFileSync(this.logFilePath, JSON.stringify(entry) + '\n', 'utf8');
    } catch {
      // ignore disk write errors
    }

    return entry;
  }

  public info(category: LogCategory, message: string, data?: Record<string, unknown>, source: 'main' | 'renderer' | 'peer' = 'main') {
    return this.log('info', category, message, data, source);
  }

  public warn(category: LogCategory, message: string, data?: Record<string, unknown>, source: 'main' | 'renderer' | 'peer' = 'main') {
    return this.log('warn', category, message, data, source);
  }

  public error(category: LogCategory, message: string, data?: Record<string, unknown>, source: 'main' | 'renderer' | 'peer' = 'main') {
    return this.log('error', category, message, data, source);
  }

  public getLogs(opts?: { category?: string; level?: string; sinceId?: number; limit?: number }): DuoLogEntry[] {
    let list = this.entries;
    if (opts?.sinceId && opts.sinceId > 0) {
      list = list.filter((e) => e.id > opts.sinceId!);
    }
    if (opts?.category && opts.category !== 'all') {
      list = list.filter((e) => e.category === opts.category);
    }
    if (opts?.level && opts.level !== 'all') {
      list = list.filter((e) => e.level === opts.level);
    }
    const lim = Math.max(1, Math.min(1500, opts?.limit || 400));
    return list.slice(-lim);
  }

  public clear(): void {
    this.entries = [];
    try {
      fs.writeFileSync(this.logFilePath, '', 'utf8');
    } catch {
      // ignore
    }
    this.info('system', 'Logs cleared');
  }

  public getLogFilePath(): string {
    return this.logFilePath;
  }

  public subscribe(fn: (entry: DuoLogEntry) => void): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }
}

export const duoLogger = new DuoLogger();
