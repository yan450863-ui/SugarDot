import { accessibility } from '@kit.AccessibilityKit';

// Retain only booleans about our own extension. A failed query is not an empty list.
class OwnRegistration {
  present?: boolean;
  hidden?: boolean;
  retrieve?: boolean;

  static query(self: string, state: accessibility.AbilityState): OwnRegistration {
    const result = new OwnRegistration();
    try {
      const entries = accessibility.getAccessibilityExtensionListSync('all', state).filter((info) =>
        info.bundleName === self && (info.name === 'StudyAccess' || info.id === self + '/StudyAccess'));
      if (entries.length > 1) return result;
      result.present = entries.length === 1;
      if (result.present) {
        const entry = entries[0];
        if (typeof entry.needHide === 'boolean') result.hidden = entry.needHide;
        if (Array.isArray(entry.capabilities)) result.retrieve = entry.capabilities.includes('retrieve');
      }
    } catch (_) {}
    return result;
  }
}

// Registration, eligibility for a handshake, and a live connection are different things.
export class StudyGate {
  supported?: boolean;
  installed: OwnRegistration = new OwnRegistration();
  enabled: OwnRegistration = new OwnRegistration();
  disabled: OwnRegistration = new OwnRegistration();

  static inspect(self: string): StudyGate {
    const gate = new StudyGate();
    if (!self) return gate;
    try { gate.supported = canIUse('SystemCapability.BarrierFree.Accessibility.Core'); } catch (_) {}
    if (gate.supported) {
      gate.installed = OwnRegistration.query(self, 'install');
      gate.disabled = OwnRegistration.query(self, 'disable');
      gate.enabled = OwnRegistration.query(self, 'enable');
    }
    return gate;
  }

  status(): string {
    if (this.supported === false) return 'unsupported';
    const i = this.installed.present;
    const e = this.enabled.present;
    const d = this.disabled.present;
    if (i === undefined || e === undefined || d === undefined) return 'unknown';
    if (!i) return e || d ? 'unknown' : 'missing';
    if (e && d) return 'unknown';
    if (!e && this.installed.hidden) return 'hidden';
    if (e && this.enabled.retrieve === false) return 'limited';
    if (this.installed.retrieve === false) return 'unconfigured';
    if (!this.installed.retrieve) return 'unknown';
    if (!e) return d ? 'disabled' : 'unknown';
    return this.enabled.retrieve ? 'enabled' : 'unknown';
  }
}
