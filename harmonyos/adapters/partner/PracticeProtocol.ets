// A versioned, closed pair for integration testing. No discovery, arbitrary addresses or broadcast payloads.
export class PracticeProtocol {
  static readonly reader: string = 'org.sugardot.lab.reader';
  static readonly source: string = 'org.sugardot.lab.practice';
  static readonly request: string = 'org.sugardot.lab.practice.QUESTION_V2';
  static readonly response: string = 'org.sugardot.lab.reader.QUESTION_V2_RESULT';
  static readonly wait: number = 1800;
  static readonly lifetime: number = 60000;
  static fresh(sent: number): boolean {
    const now = Date.now();
    return Number.isSafeInteger(sent) && now >= sent && now - sent < PracticeProtocol.wait;
  }
  static validHost(host: string): boolean {
    if (typeof host !== 'string' || !host || host.length > 259 || /[\s\x00-\x1f]/.test(host)) return false;
    const parts = host.split(':');
    if (parts.length > 2 || parts[0].length > 253 || (parts.length === 2 &&
        (!/^[0-9]{1,5}$/.test(parts[1]) || Number(parts[1]) < 1 || Number(parts[1]) > 65535))) return false;
    return parts[0].split('.').every((part: string) => /^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$/.test(part));
  }
  static validTicket(value: string): boolean {
    return typeof value === 'string' && /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/i.test(value);
  }
}
