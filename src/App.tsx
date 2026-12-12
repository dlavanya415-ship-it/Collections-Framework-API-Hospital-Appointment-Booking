import React, { useEffect, useMemo, useState } from 'react';
import {
  Activity,
  CalendarClock,
  CheckCircle2,
  Database,
  FileCode2,
  FlaskConical,
  Gauge,
  Plus,
  Search,
  ShieldCheck,
  X,
  AlertTriangle,
} from 'lucide-react';

type AppointmentStatus =
  | 'SCHEDULED'
  | 'CHECKED_IN'
  | 'IN_PROGRESS'
  | 'COMPLETED'
  | 'CANCELLED'
  | 'NO_SHOW';

type PriorityTier = 'EMERGENCY' | 'URGENT' | 'ROUTINE' | 'FOLLOW_UP';

interface Appointment {
  id: string;
  patientId: string;
  patientName: string;
  doctorId: string;
  department: string;
  scheduledAt: string;
  durationMinutes: number;
  status: AppointmentStatus;
  priority: PriorityTier;
  notes: string;
}

interface DepartmentSummary {
  department: string;
  totalCount: number;
  urgentCount: number;
  activeCount: number;
  completedCount: number;
  cancelledCount: number;
  totalDurationMinutes: number;
  averageDurationMinutes: number;
}

interface DoctorUtilizationSummary {
  doctorId: string;
  bookedCount: number;
  totalMinutes: number;
  dailyCapacityRatio: number;
  urgentCases: number;
}

interface AnalyticsReport {
  totalAppointments: number;
  parallelStreamUsed: boolean;
  activeUrgentCount: number;
  nonUrgentOrInactiveCount: number;
  durationSummary: {
    minMinutes: number;
    maxMinutes: number;
    totalMinutes: number;
    averageMinutes: number;
  };
  byDepartment: DepartmentSummary[];
  topBusiestDoctors: DoctorUtilizationSummary[];
}

interface OperationTimingSnapshot {
  operation: string;
  count: number;
  errors: number;
  minNs: number;
  avgNs: number;
  p95Ns: number;
  p99Ns: number;
  maxNs: number;
  totalMs: number;
}

interface HealthReport {
  status: 'HEALTHY' | 'DEGRADED' | 'UNHEALTHY';
  uptimeMs: number;
  totalRecords: number;
  navigableSetSize: number;
  bookedSlotKeys: number;
  urgentQueueSize: number;
  registeredIndexes: number;
  invariantsValid: boolean;
  totalOperations: number;
  failedOperations: number;
  errorRatePercent: number;
  heapUsedMb: number;
  heapMaxMb: number;
  heapFreeMb: number;
  operationTimings: OperationTimingSnapshot[];
  errorCodeCounts: Record<string, number>;
}

interface DemoPayload {
  hospitalName: string;
  bookedCount: number;
  activeDepartments: number;
  bookedSlotCount?: number;
  urgentQueueCount?: number;
  totalRecords: number;
  conflictGuardCode: string;
  wrongTypeSaveCode: string;
  wrongTypeLookupCode: string;
  appointments: Appointment[];
  urgentQueue?: Appointment[];
  analytics?: AnalyticsReport;
  health?: HealthReport;
}

interface BenchmarkReport {
  datasetSize: number;
  lookupIterations: number;
  savedRecords: number;
  bulkInsertMs: number;
  insertThroughputPerSec: number;
  primaryLookupTotalMs: number;
  primaryLookupAvgNs: number;
  slotConflictCheckAvgNs: number;
  bookedSlotKeyCount: number;
  secondaryLookupTotalMs: number;
  secondaryLookupAvgUs: number;
  rangeWindowMatches: number;
  rangeQueryAvgUs: number;
  coldSnapshotMs: number;
  warmSnapshotAvgNs: number;
  urgentQueueSize: number;
  urgentViewReadAvgNs: number;
  streamAnalyticsMs: number;
  analyticsParallelUsed: boolean;
  healthCheckAvgUs: number;
  concurrentThreads: number;
  concurrentOps: number;
  concurrentStressMs: number;
  concurrentThroughputOpsPerSec: number;
  distinctSetAvgNs: number;
  activeDepartmentCount: number;
  deletedCount: number;
  deleteBatchMs: number;
  invariantsConsistent: boolean;
}

interface ConfigValidation {
  valid: boolean;
  hospitalName?: string;
  departments?: number;
  defaultPageSize?: number;
  maxAppointmentsPerDoctorPerDay?: number;
  benchmarkDatasetSize?: number;
  errorCode?: string;
  field?: string;
  message?: string;
}

interface TestRunResponse {
  passed: boolean;
  summary: string;
  output: string;
}

type NavSection = 'schedule' | 'observability' | 'benchmarks' | 'config' | 'tests';
type SortMode = 'schedule' | 'priority' | 'department';

const PRIORITY_RANK: Record<PriorityTier, number> = {
  EMERGENCY: 1,
  URGENT: 2,
  ROUTINE: 3,
  FOLLOW_UP: 4,
};

const DEPARTMENTS = [
  'Cardiology',
  'Neurology',
  'Orthopedics',
  'Pediatrics',
  'Oncology',
  'Radiology',
  'Emergency',
  'Dermatology',
];

const STATUS_TRANSITIONS: Record<AppointmentStatus, AppointmentStatus[]> = {
  SCHEDULED: ['CHECKED_IN', 'CANCELLED', 'NO_SHOW'],
  CHECKED_IN: ['IN_PROGRESS', 'CANCELLED', 'NO_SHOW'],
  IN_PROGRESS: ['COMPLETED', 'CANCELLED'],
  COMPLETED: [],
  CANCELLED: [],
  NO_SHOW: [],
};

function statusLabelColor(status: AppointmentStatus): string {
  switch (status) {
    case 'COMPLETED':
      return 'text-emerald-700';
    case 'IN_PROGRESS':
    case 'CHECKED_IN':
      return 'text-teal-700';
    case 'SCHEDULED':
      return 'text-slate-700';
    case 'CANCELLED':
    case 'NO_SHOW':
      return 'text-rose-700';
  }
}

function priorityLabelColor(priority: PriorityTier): string {
  switch (priority) {
    case 'EMERGENCY':
      return 'text-rose-700 font-semibold';
    case 'URGENT':
      return 'text-amber-700 font-semibold';
    case 'ROUTINE':
      return 'text-slate-700';
    case 'FOLLOW_UP':
      return 'text-slate-500';
  }
}

function formatDateTime(iso: string): string {
  if (!iso) return '—';
  return iso.replace('T', ' ').slice(0, 16);
}

export default function App() {
  const [activeNav, setActiveNav] = useState<NavSection>('schedule');

  // Schedule & IndexedRepository state
  const [appointments, setAppointments] = useState<Appointment[]>([]);
  const [hospitalName, setHospitalName] = useState('Meridian Medical Center');
  const [demoLoading, setDemoLoading] = useState(true);
  const [demoGuards, setDemoGuards] = useState<{
    conflictGuardCode: string;
    wrongTypeSaveCode: string;
    wrongTypeLookupCode: string;
  } | null>(null);

  const [searchQuery, setSearchQuery] = useState('');
  const [departmentFilter, setDepartmentFilter] = useState<string>('ALL');
  const [statusFilter, setStatusFilter] = useState<string>('ALL');
  const [sortMode, setSortMode] = useState<SortMode>('schedule');
  const [queueViewMode, setQueueViewMode] = useState<'all' | 'urgent'>('all');
  const [feedbackBanner, setFeedbackBanner] = useState<{
    kind: 'ok' | 'error';
    code: string;
    message: string;
  } | null>(null);

  // New Booking Modal
  const [showBookingModal, setShowBookingModal] = useState(false);
  const [formPatientName, setFormPatientName] = useState('');
  const [formPatientId, setFormPatientId] = useState('PAT-601');
  const [formDoctorId, setFormDoctorId] = useState('DOC-101');
  const [formDepartment, setFormDepartment] = useState('Cardiology');
  const [formDateTime, setFormDateTime] = useState('2026-06-15T10:30');
  const [formDuration, setFormDuration] = useState(30);
  const [formPriority, setFormPriority] = useState<PriorityTier>('ROUTINE');
  const [formNotes, setFormNotes] = useState('');

  // Benchmarks state
  const [benchSize, setBenchSize] = useState(100000);
  const [benchIterations, setBenchIterations] = useState(10000);
  const [benchLoading, setBenchLoading] = useState(false);
  const [benchReport, setBenchReport] = useState<BenchmarkReport | null>(null);
  const [benchError, setBenchError] = useState<string | null>(null);

  // Config state
  const [yamlContent, setYamlContent] = useState('');
  const [configValidation, setConfigValidation] = useState<ConfigValidation | null>(null);
  const [configLoading, setConfigLoading] = useState(false);

  // Tests state
  const [testRunning, setTestRunning] = useState(false);
  const [testResult, setTestResult] = useState<TestRunResponse | null>(null);

  // Observability & Analytics state
  const [analyticsReport, setAnalyticsReport] = useState<AnalyticsReport | null>(null);
  const [healthReport, setHealthReport] = useState<HealthReport | null>(null);
  const [observabilityLoading, setObservabilityLoading] = useState(false);

  const loadJavaDemo = async () => {
    setDemoLoading(true);
    try {
      const res = await fetch('/api/demo');
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data: DemoPayload = await res.json();
      setHospitalName(data.hospitalName || 'Meridian Medical Center');
      setAppointments(
        data.appointments.map((a) => ({
          ...a,
          patientId: a.patientId || `PAT-${a.id.slice(-3)}`,
          durationMinutes: a.durationMinutes || 30,
          notes: a.notes || 'Synced from IndexedRepository',
        }))
      );
      setDemoGuards({
        conflictGuardCode: data.conflictGuardCode,
        wrongTypeSaveCode: data.wrongTypeSaveCode,
        wrongTypeLookupCode: data.wrongTypeLookupCode,
      });
      if (data.analytics) setAnalyticsReport(data.analytics);
      if (data.health) setHealthReport(data.health);
    } catch (err) {
      setFeedbackBanner({
        kind: 'error',
        code: 'ERR_ENGINE_UNAVAILABLE',
        message: err instanceof Error ? err.message : 'Unable to reach Java engine',
      });
    } finally {
      setDemoLoading(false);
    }
  };

  const loadObservability = async () => {
    setObservabilityLoading(true);
    try {
      const res = await fetch('/api/observability');
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data: { health: HealthReport; analytics: AnalyticsReport } = await res.json();
      setHealthReport(data.health);
      setAnalyticsReport(data.analytics);
    } catch (err) {
      setFeedbackBanner({
        kind: 'error',
        code: 'ERR_OBSERVABILITY_IO',
        message: err instanceof Error ? err.message : 'Failed to refresh observability metrics',
      });
    } finally {
      setObservabilityLoading(false);
    }
  };

  const loadConfig = async () => {
    setConfigLoading(true);
    try {
      const res = await fetch('/api/config');
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data = await res.json();
      setYamlContent(data.yamlContent || '');
      setConfigValidation(data.validation || null);
    } catch (err) {
      setConfigValidation({
        valid: false,
        errorCode: 'ERR_CONFIG_IO',
        message: err instanceof Error ? err.message : 'Failed to load config',
      });
    } finally {
      setConfigLoading(false);
    }
  };

  useEffect(() => {
    loadJavaDemo();
    loadConfig();
  }, []);

  // Derived collections mirroring IndexedRepository Sets & Sorted Lists
  const activeDepartmentsSet = useMemo(() => {
    const set = new Set<string>();
    appointments.forEach((a) => set.add(a.department));
    return Array.from(set).sort();
  }, [appointments]);

  const activeStatusesSet = useMemo(() => {
    const set = new Set<AppointmentStatus>();
    appointments.forEach((a) => set.add(a.status));
    return Array.from(set);
  }, [appointments]);

  // Mirror bookedDoctorSlotKeys Set<String> quantized at 15-minute intervals
  const bookedSlotKeysSet = useMemo(() => {
    const keys = new Set<string>();
    const granularity = 15;
    appointments.forEach((apt) => {
      if (apt.status === 'CANCELLED' || apt.status === 'NO_SHOW') return;
      const start = new Date(apt.scheduledAt);
      if (Number.isNaN(start.getTime())) return;
      const endMs = start.getTime() + (apt.durationMinutes || 30) * 60_000;
      const startMins = start.getHours() * 60 + start.getMinutes();
      const quantizedMins = Math.floor(startMins / granularity) * granularity;
      const cursor = new Date(start);
      cursor.setHours(Math.floor(quantizedMins / 60), quantizedMins % 60, 0, 0);
      while (cursor.getTime() < endMs) {
        const hh = String(cursor.getHours()).padStart(2, '0');
        const mm = String(cursor.getMinutes()).padStart(2, '0');
        const datePrefix = apt.scheduledAt.slice(0, 10);
        keys.add(`${apt.doctorId}|${datePrefix}T${hh}:${mm}`);
        cursor.setMinutes(cursor.getMinutes() + granularity);
      }
    });
    return keys;
  }, [appointments]);

  // Mirror VIEW_URGENT_PRIORITY sorted List view (EMERGENCY/URGENT active appointments)
  const urgentQueueList = useMemo(() => {
    return appointments
      .filter(
        (a) =>
          (a.priority === 'EMERGENCY' || a.priority === 'URGENT') &&
          a.status !== 'CANCELLED' &&
          a.status !== 'NO_SHOW' &&
          a.status !== 'COMPLETED'
      )
      .sort(
        (left, right) =>
          PRIORITY_RANK[left.priority] - PRIORITY_RANK[right.priority] ||
          left.scheduledAt.localeCompare(right.scheduledAt) ||
          left.id.localeCompare(right.id)
      );
  }, [appointments]);

  const filteredAppointments = useMemo(() => {
    const source = queueViewMode === 'urgent' ? urgentQueueList : appointments;
    const q = searchQuery.trim().toLowerCase();
    const filtered = source.filter((a) => {
      if (departmentFilter !== 'ALL' && a.department !== departmentFilter) return false;
      if (statusFilter !== 'ALL' && a.status !== statusFilter) return false;
      if (!q) return true;
      return (
        a.id.toLowerCase().includes(q) ||
        a.patientName.toLowerCase().includes(q) ||
        a.doctorId.toLowerCase().includes(q) ||
        a.department.toLowerCase().includes(q)
      );
    });

    if (queueViewMode === 'urgent' && sortMode === 'schedule') {
      return filtered;
    }

    return [...filtered].sort((left, right) => {
      if (sortMode === 'priority') {
        const pCmp = PRIORITY_RANK[left.priority] - PRIORITY_RANK[right.priority];
        if (pCmp !== 0) return pCmp;
        return left.scheduledAt.localeCompare(right.scheduledAt) || left.id.localeCompare(right.id);
      }
      if (sortMode === 'department') {
        const dCmp = left.department.localeCompare(right.department);
        if (dCmp !== 0) return dCmp;
        return left.scheduledAt.localeCompare(right.scheduledAt) || left.id.localeCompare(right.id);
      }
      const tCmp = left.scheduledAt.localeCompare(right.scheduledAt);
      if (tCmp !== 0) return tCmp;
      return PRIORITY_RANK[left.priority] - PRIORITY_RANK[right.priority] || left.id.localeCompare(right.id);
    });
  }, [appointments, urgentQueueList, queueViewMode, departmentFilter, statusFilter, searchQuery, sortMode]);

  const handleBookAppointment = (e: React.FormEvent) => {
    e.preventDefault();
    if (!formPatientName.trim() || !formPatientId.trim() || !formDoctorId.trim()) {
      setFeedbackBanner({
        kind: 'error',
        code: 'ERR_INVALID_INPUT',
        message: 'Patient name, patient ID, and doctor ID are required.',
      });
      return;
    }
    if (!DEPARTMENTS.includes(formDepartment)) {
      setFeedbackBanner({
        kind: 'error',
        code: 'ERR_UNSUPPORTED_DEPARTMENT',
        message: `Department '${formDepartment}' is not in supportedDepartments.`,
      });
      return;
    }
    const timePart = formDateTime.split('T')[1] || '';
    if (timePart < '07:00' || timePart > '20:00') {
      setFeedbackBanner({
        kind: 'error',
        code: 'ERR_OUTSIDE_WORKING_HOURS',
        message: 'Appointment must fall within configured working hours 07:00–20:00.',
      });
      return;
    }

    const candidateStart = new Date(formDateTime);
    const candidateEndMs = candidateStart.getTime() + formDuration * 60_000;
    const granularity = 15;
    const startMins = candidateStart.getHours() * 60 + candidateStart.getMinutes();
    const quantizedMins = Math.floor(startMins / granularity) * granularity;
    const cursor = new Date(candidateStart);
    cursor.setHours(Math.floor(quantizedMins / 60), quantizedMins % 60, 0, 0);
    const datePrefix = formDateTime.slice(0, 10);
    let collidingKey: string | null = null;
    while (cursor.getTime() < candidateEndMs) {
      const hh = String(cursor.getHours()).padStart(2, '0');
      const mm = String(cursor.getMinutes()).padStart(2, '0');
      const key = `${formDoctorId.trim()}|${datePrefix}T${hh}:${mm}`;
      if (bookedSlotKeysSet.has(key)) {
        collidingKey = key;
        break;
      }
      cursor.setMinutes(cursor.getMinutes() + granularity);
    }

    if (collidingKey) {
      setFeedbackBanner({
        kind: 'error',
        code: 'ERR_SLOT_CONFLICT',
        message: `Doctor slot key already booked in conflict Set: ${collidingKey}`,
      });
      return;
    }

    const candidateStartMs = candidateStart.getTime();
    const conflict = appointments.find((existing) => {
      if (existing.doctorId !== formDoctorId.trim()) return false;
      if (existing.status === 'CANCELLED' || existing.status === 'NO_SHOW') return false;
      const exStart = new Date(existing.scheduledAt).getTime();
      const exEnd = exStart + (existing.durationMinutes || 30) * 60_000;
      return candidateStartMs < exEnd && exStart < candidateEndMs;
    });

    if (conflict) {
      setFeedbackBanner({
        kind: 'error',
        code: 'ERR_SLOT_CONFLICT',
        message: `Doctor ${formDoctorId.trim()} already has overlapping appointment ${conflict.id}.`,
      });
      return;
    }

    const nextId = `APT-${1001 + appointments.length}`;
    const created: Appointment = {
      id: nextId,
      patientId: formPatientId.trim(),
      patientName: formPatientName.trim(),
      doctorId: formDoctorId.trim(),
      department: formDepartment,
      scheduledAt: formDateTime,
      durationMinutes: formDuration,
      status: 'SCHEDULED',
      priority: formPriority,
      notes: formNotes.trim(),
    };

    setAppointments((prev) => [...prev, created]);
    setFeedbackBanner({
      kind: 'ok',
      code: 'BOOKED',
      message: `Booked ${created.id} for ${created.patientName} in ${created.department}.`,
    });
    setFormPatientName('');
    setFormNotes('');
    setShowBookingModal(false);
  };

  const handleTransitionStatus = (id: string, nextStatus: AppointmentStatus) => {
    setAppointments((prev) =>
      prev.map((apt) => (apt.id === id ? { ...apt, status: nextStatus } : apt))
    );
    setFeedbackBanner({
      kind: 'ok',
      code: 'STATUS_UPDATED',
      message: `Transitioned ${id} to ${nextStatus}.`,
    });
  };

  const handleRunBenchmark = async () => {
    setBenchLoading(true);
    setBenchError(null);
    try {
      const res = await fetch('/api/benchmark', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ size: benchSize, iterations: benchIterations }),
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.error || `HTTP ${res.status}`);
      setBenchReport(data);
    } catch (err) {
      setBenchError(err instanceof Error ? err.message : 'Benchmark failed');
    } finally {
      setBenchLoading(false);
    }
  };

  const handleValidateYaml = async () => {
    setConfigLoading(true);
    try {
      const res = await fetch('/api/config/validate', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ yamlContent }),
      });
      const data: ConfigValidation = await res.json();
      setConfigValidation(data);
    } catch (err) {
      setConfigValidation({
        valid: false,
        errorCode: 'ERR_CONFIG_IO',
        message: err instanceof Error ? err.message : 'Validation request failed',
      });
    } finally {
      setConfigLoading(false);
    }
  };

  const handleRunTests = async () => {
    setTestRunning(true);
    try {
      const res = await fetch('/api/tests', { method: 'POST' });
      const data: TestRunResponse = await res.json();
      setTestResult(data);
    } catch (err) {
      setTestResult({
        passed: false,
        summary: 'Failed to execute Maven test suite',
        output: err instanceof Error ? err.message : 'Unknown error',
      });
    } finally {
      setTestRunning(false);
    }
  };

  const navItems: { id: NavSection; label: string; icon: React.ReactNode }[] = [
    { id: 'schedule', label: 'Appointments', icon: <CalendarClock className="w-4 h-4" /> },
    { id: 'observability', label: 'Analytics & Health', icon: <Activity className="w-4 h-4" /> },
    { id: 'benchmarks', label: 'Benchmarks', icon: <Gauge className="w-4 h-4" /> },
    { id: 'config', label: 'YAML Config', icon: <FileCode2 className="w-4 h-4" /> },
    { id: 'tests', label: 'Tests & CI', icon: <FlaskConical className="w-4 h-4" /> },
  ];

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900 flex flex-col lg:flex-row">
      {/* Sidebar */}
      <aside className="w-full lg:w-64 shrink-0 bg-white border-b lg:border-b-0 lg:border-r border-slate-200 flex flex-col">
        <div className="h-16 px-6 flex items-center border-b border-slate-200">
          <span className="text-base font-semibold tracking-tight text-slate-900 whitespace-nowrap">
            Meridian Clinical
          </span>
        </div>

        <nav className="p-3 flex lg:flex-col gap-1 overflow-x-auto">
          {navItems.map((item) => {
            const active = activeNav === item.id;
            return (
              <button
                key={item.id}
                onClick={() => setActiveNav(item.id)}
                className={`flex items-center gap-2.5 px-3 py-2 text-sm font-medium rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                  active
                    ? 'bg-slate-900 text-white'
                    : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
                }`}
              >
                {item.icon}
                <span>{item.label}</span>
              </button>
            );
          })}
        </nav>

        <div className="hidden lg:block mt-auto p-4 border-t border-slate-200 text-xs text-slate-500 space-y-2">
          <div className="font-medium text-slate-700">Repository Structures</div>
          <div className="space-y-1 tabular-nums">
            <div className="flex justify-between">
              <span>Primary Map</span>
              <span className="font-mono text-slate-700">HashMap</span>
            </div>
            <div className="flex justify-between">
              <span>Index Buckets</span>
              <span className="font-mono text-slate-700">6 Maps</span>
            </div>
            <div className="flex justify-between">
              <span>Ordered View</span>
              <span className="font-mono text-slate-700">TreeSet</span>
            </div>
            <div className="flex justify-between">
              <span>Snapshot Cache</span>
              <span className="font-mono text-slate-700">List.copyOf</span>
            </div>
          </div>
        </div>
      </aside>

      {/* Main Content */}
      <div className="flex-1 flex flex-col min-w-0">
        {/* Top Bar Contract: Breadcrumb on left, 1 primary action on right */}
        <header className="h-16 px-6 bg-white border-b border-slate-200 flex items-center justify-between gap-8">
          <div className="flex items-center gap-2 text-sm text-slate-500 min-w-0">
            <span className="text-slate-900 font-medium truncate">{hospitalName}</span>
            <span aria-hidden="true">/</span>
            <span className="truncate">
              {navItems.find((n) => n.id === activeNav)?.label}
            </span>
          </div>

          <button
            onClick={() => setShowBookingModal(true)}
            className="inline-flex items-center gap-2 px-4 py-2 text-xs font-medium text-white bg-teal-700 hover:bg-teal-800 rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <Plus className="w-3.5 h-3.5" />
            <span>Book Appointment</span>
          </button>
        </header>

        <main className="flex-1 p-6 lg:p-8 max-w-6xl w-full mx-auto space-y-6">
          {feedbackBanner && (
            <div
              className={`flex items-center justify-between gap-4 px-4 py-3 rounded-lg border text-sm ${
                feedbackBanner.kind === 'ok'
                  ? 'bg-emerald-50 border-emerald-200 text-emerald-900'
                  : 'bg-rose-50 border-rose-200 text-rose-900'
              }`}
            >
              <div className="flex items-center gap-2.5 min-w-0">
                {feedbackBanner.kind === 'ok' ? (
                  <CheckCircle2 className="w-4 h-4 shrink-0 text-emerald-700" />
                ) : (
                  <AlertTriangle className="w-4 h-4 shrink-0 text-rose-700" />
                )}
                <span className="font-mono text-xs font-semibold shrink-0">{feedbackBanner.code}</span>
                <span className="truncate">{feedbackBanner.message}</span>
              </div>
              <button
                onClick={() => setFeedbackBanner(null)}
                aria-label="Dismiss notification"
                className="p-1 rounded hover:bg-black/5 cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
          )}

          {activeNav === 'schedule' && (
            <>
              <div className="flex flex-col md:flex-row md:items-end justify-between gap-4">
                <div>
                  <h1 className="text-2xl font-semibold tracking-tight text-slate-900">
                    Indexed Appointment Queue
                  </h1>
                  <p className="text-sm text-slate-500 mt-1">
                    Backed by primary Map lookup, secondary index sets, and Comparable / Comparator ordering.
                  </p>
                </div>

                <button
                  onClick={loadJavaDemo}
                  disabled={demoLoading}
                  className="px-4 py-2 text-xs font-medium text-slate-700 bg-white border border-slate-200 hover:bg-slate-50 rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer disabled:opacity-50"
                >
                  {demoLoading ? 'Syncing Java Engine...' : 'Reset from Java Engine'}
                </button>
              </div>

              {/* Summary Strip (Unboxed hairline grid, no nested card sandwiches) */}
              <div className="grid grid-cols-2 lg:grid-cols-4 bg-white border border-slate-200 rounded-lg divide-y lg:divide-y-0 lg:divide-x divide-slate-200">
                <div className="p-4">
                  <div className="text-xs text-slate-500">Total Indexed Records</div>
                  <div className="text-2xl font-semibold tabular-nums mt-1 text-slate-900">
                    {appointments.length}
                  </div>
                </div>
                <div className="p-4">
                  <div className="text-xs text-slate-500">Booked Slot Keys (Set)</div>
                  <div className="text-2xl font-semibold tabular-nums mt-1 text-slate-900">
                    {bookedSlotKeysSet.size}
                  </div>
                </div>
                <div className="p-4">
                  <div className="text-xs text-slate-500">Urgent Triage View (List)</div>
                  <div className="text-2xl font-semibold tabular-nums mt-1 text-amber-700">
                    {urgentQueueList.length}
                  </div>
                </div>
                <div className="p-4">
                  <div className="text-xs text-slate-500">Active Departments (Set)</div>
                  <div className="text-2xl font-semibold tabular-nums mt-1 text-slate-900">
                    {activeDepartmentsSet.length}
                  </div>
                </div>
              </div>

              {/* Filter & Comparator Toolbar */}
              <div className="flex flex-col lg:flex-row lg:items-center justify-between gap-3 bg-white border border-slate-200 rounded-lg p-3">
                <div className="flex flex-1 items-center gap-2 min-w-0">
                  <Search className="w-4 h-4 text-slate-400 shrink-0 ml-1" />
                  <input
                    type="text"
                    value={searchQuery}
                    onChange={(e) => setSearchQuery(e.target.value)}
                    placeholder="Lookup by ID, patient, doctor, or department..."
                    className="w-full text-sm bg-transparent focus:outline-none text-slate-900 placeholder:text-slate-400"
                  />
                </div>

                <div className="flex flex-wrap items-center gap-2">
                  <div className="flex items-center gap-1 p-1 bg-slate-100 rounded-md">
                    <button
                      onClick={() => setQueueViewMode('all')}
                      className={`px-2.5 py-1 text-xs font-medium rounded transition-colors whitespace-nowrap cursor-pointer ${
                        queueViewMode === 'all'
                          ? 'bg-white text-slate-900 shadow-xs'
                          : 'text-slate-600 hover:text-slate-900'
                      }`}
                    >
                      All Queue
                    </button>
                    <button
                      onClick={() => setQueueViewMode('urgent')}
                      className={`px-2.5 py-1 text-xs font-medium rounded transition-colors whitespace-nowrap cursor-pointer ${
                        queueViewMode === 'urgent'
                          ? 'bg-white text-amber-800 shadow-xs'
                          : 'text-slate-600 hover:text-slate-900'
                      }`}
                    >
                      Urgent Triage ({urgentQueueList.length})
                    </button>
                  </div>

                  <select
                    aria-label="Filter by department"
                    value={departmentFilter}
                    onChange={(e) => setDepartmentFilter(e.target.value)}
                    className="text-xs font-medium bg-slate-50 border border-slate-200 rounded-md px-2.5 py-1.5 text-slate-700"
                  >
                    <option value="ALL">All Departments</option>
                    {DEPARTMENTS.map((d) => (
                      <option key={d} value={d}>
                        {d}
                      </option>
                    ))}
                  </select>

                  <select
                    aria-label="Filter by status"
                    value={statusFilter}
                    onChange={(e) => setStatusFilter(e.target.value)}
                    className="text-xs font-medium bg-slate-50 border border-slate-200 rounded-md px-2.5 py-1.5 text-slate-700"
                  >
                    <option value="ALL">All Statuses</option>
                    <option value="SCHEDULED">Scheduled</option>
                    <option value="CHECKED_IN">Checked In</option>
                    <option value="IN_PROGRESS">In Progress</option>
                    <option value="COMPLETED">Completed</option>
                    <option value="CANCELLED">Cancelled</option>
                  </select>

                  <div className="flex items-center gap-1 p-1 bg-slate-100 rounded-md">
                    {(['schedule', 'priority', 'department'] as SortMode[]).map((mode) => (
                      <button
                        key={mode}
                        onClick={() => setSortMode(mode)}
                        className={`px-2.5 py-1 text-xs font-medium rounded transition-colors whitespace-nowrap cursor-pointer ${
                          sortMode === mode
                            ? 'bg-white text-slate-900 shadow-xs'
                            : 'text-slate-600 hover:text-slate-900'
                        }`}
                      >
                        {mode === 'schedule' ? 'Time' : mode === 'priority' ? 'Priority' : 'Department'}
                      </button>
                    ))}
                  </div>
                </div>
              </div>

              {/* High-Density Data Table */}
              <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
                <div className="overflow-x-auto">
                  <table className="w-full text-left border-collapse">
                    <thead>
                      <tr className="border-b border-slate-200 bg-slate-50 text-xs font-medium text-slate-500">
                        <th className="py-2.5 px-4">ID</th>
                        <th className="py-2.5 px-4">Patient</th>
                        <th className="py-2.5 px-4">Department & Doctor</th>
                        <th className="py-2.5 px-4">Scheduled</th>
                        <th className="py-2.5 px-4">Priority</th>
                        <th className="py-2.5 px-4">Status</th>
                        <th className="py-2.5 px-4 text-right">Action</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-200 text-sm">
                      {demoLoading ? (
                        <tr>
                          <td colSpan={7} className="py-8 text-center text-slate-500">
                            Loading Java repository records...
                          </td>
                        </tr>
                      ) : filteredAppointments.length === 0 ? (
                        <tr>
                          <td colSpan={7} className="py-10 text-center text-slate-500">
                            No appointments match the active index filter.
                          </td>
                        </tr>
                      ) : (
                        filteredAppointments.map((apt) => {
                          const nextOptions = STATUS_TRANSITIONS[apt.status] || [];
                          return (
                            <tr key={apt.id} className="hover:bg-slate-50 transition-colors">
                              <td className="py-2.5 px-4 font-mono text-xs text-slate-700 tabular-nums whitespace-nowrap">
                                {apt.id}
                              </td>
                              <td className="py-2.5 px-4">
                                <div className="font-medium text-slate-900">{apt.patientName}</div>
                                <div className="text-xs text-slate-500 font-mono">{apt.patientId}</div>
                              </td>
                              <td className="py-2.5 px-4 text-slate-700">
                                <span>{apt.department}</span>
                                <span className="text-slate-400 mx-1.5" aria-hidden="true">·</span>
                                <span className="font-mono text-xs text-slate-500">{apt.doctorId}</span>
                              </td>
                              <td className="py-2.5 px-4 font-mono text-xs text-slate-700 tabular-nums whitespace-nowrap">
                                {formatDateTime(apt.scheduledAt)}
                              </td>
                              <td className={`py-2.5 px-4 text-xs whitespace-nowrap ${priorityLabelColor(apt.priority)}`}>
                                {apt.priority}
                              </td>
                              <td className={`py-2.5 px-4 text-xs font-medium whitespace-nowrap ${statusLabelColor(apt.status)}`}>
                                {apt.status}
                              </td>
                              <td className="py-2.5 px-4 text-right whitespace-nowrap">
                                {nextOptions.length > 0 ? (
                                  <select
                                    aria-label={`Transition status for ${apt.id}`}
                                    defaultValue=""
                                    onChange={(e) => {
                                      if (e.target.value) {
                                        handleTransitionStatus(apt.id, e.target.value as AppointmentStatus);
                                        e.target.value = '';
                                      }
                                    }}
                                    className="text-xs bg-white border border-slate-200 rounded px-2 py-1 text-slate-700 cursor-pointer"
                                  >
                                    <option value="" disabled>
                                      Update status
                                    </option>
                                    {nextOptions.map((st) => (
                                      <option key={st} value={st}>
                                        {st}
                                      </option>
                                    ))}
                                  </select>
                                ) : (
                                  <span className="text-xs text-slate-400">Finalized</span>
                                )}
                              </td>
                            </tr>
                          );
                        })
                      )}
                    </tbody>
                  </table>
                </div>
              </div>

              {/* Verified Non-Crashing Safety Guards from Java Engine */}
              {demoGuards && (
                <div className="bg-white border border-slate-200 rounded-lg p-5 space-y-3">
                  <div className="flex items-center gap-2 text-sm font-semibold text-slate-900">
                    <ShieldCheck className="w-4 h-4 text-teal-700" />
                    <span>Live Java Engine Non-Crashing Input & Type Guards</span>
                  </div>
                  <div className="grid grid-cols-1 md:grid-cols-3 gap-4 text-xs">
                    <div className="border border-slate-200 rounded-md p-3">
                      <div className="text-slate-500">Doctor Overlap Policy</div>
                      <div className="font-mono font-semibold text-slate-900 mt-1">
                        {demoGuards.conflictGuardCode}
                      </div>
                    </div>
                    <div className="border border-slate-200 rounded-md p-3">
                      <div className="text-slate-500">Wrong-Type Entity Guard</div>
                      <div className="font-mono font-semibold text-slate-900 mt-1">
                        {demoGuards.wrongTypeSaveCode}
                      </div>
                    </div>
                    <div className="border border-slate-200 rounded-md p-3">
                      <div className="text-slate-500">Wrong-Type Primary Key Guard</div>
                      <div className="font-mono font-semibold text-slate-900 mt-1">
                        {demoGuards.wrongTypeLookupCode}
                      </div>
                    </div>
                  </div>
                </div>
              )}
            </>
          )}

          {activeNav === 'observability' && (
            <>
              <div className="flex flex-col md:flex-row md:items-end justify-between gap-4">
                <div>
                  <h1 className="text-2xl font-semibold tracking-tight text-slate-900">
                    Stream Analytics & Engine Health
                  </h1>
                  <p className="text-sm text-slate-500 mt-1">
                    Java Stream department aggregations, per-operation latency percentiles, and collection invariant verification.
                  </p>
                </div>

                <button
                  onClick={loadObservability}
                  disabled={observabilityLoading}
                  className="px-4 py-2 text-xs font-medium text-white bg-slate-900 hover:bg-slate-800 rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer disabled:opacity-50"
                >
                  {observabilityLoading ? 'Refreshing Metrics...' : 'Refresh Metrics'}
                </button>
              </div>

              {healthReport && (
                <div className="grid grid-cols-2 lg:grid-cols-4 bg-white border border-slate-200 rounded-lg divide-y lg:divide-y-0 lg:divide-x divide-slate-200">
                  <div className="p-4">
                    <div className="text-xs text-slate-500">Engine Health Status</div>
                    <div
                      className={`text-2xl font-semibold mt-1 ${
                        healthReport.status === 'HEALTHY'
                          ? 'text-emerald-700'
                          : healthReport.status === 'DEGRADED'
                            ? 'text-amber-700'
                            : 'text-rose-700'
                      }`}
                    >
                      {healthReport.status}
                    </div>
                  </div>
                  <div className="p-4">
                    <div className="text-xs text-slate-500">Cross-Index Invariants</div>
                    <div className="text-2xl font-semibold tabular-nums mt-1 text-slate-900">
                      {healthReport.invariantsValid ? 'Valid' : 'Drift Detected'}
                    </div>
                  </div>
                  <div className="p-4">
                    <div className="text-xs text-slate-500">Recorded Ops & Error Rate</div>
                    <div className="text-2xl font-semibold tabular-nums mt-1 text-slate-900">
                      {healthReport.totalOperations} · {healthReport.errorRatePercent.toFixed(1)}%
                    </div>
                  </div>
                  <div className="p-4">
                    <div className="text-xs text-slate-500">JVM Heap Used / Max</div>
                    <div className="text-2xl font-semibold tabular-nums mt-1 text-slate-900">
                      {healthReport.heapUsedMb} / {healthReport.heapMaxMb} MB
                    </div>
                  </div>
                </div>
              )}

              {healthReport && (
                <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
                  <div className="px-5 py-3.5 border-b border-slate-200 flex items-center justify-between text-xs text-slate-500">
                    <span className="font-medium text-slate-900">Per-Operation Timing Telemetry</span>
                    <span className="font-mono tabular-nums">
                      Free Heap: {healthReport.heapFreeMb} MB · Failed Ops: {healthReport.failedOperations}
                    </span>
                  </div>
                  <div className="overflow-x-auto">
                    <table className="w-full text-left border-collapse text-sm">
                      <thead>
                        <tr className="border-b border-slate-200 bg-slate-50 text-xs font-medium text-slate-500">
                          <th className="py-2.5 px-4">Operation</th>
                          <th className="py-2.5 px-4 text-right">Calls</th>
                          <th className="py-2.5 px-4 text-right">Errors</th>
                          <th className="py-2.5 px-4 text-right">Avg (ns)</th>
                          <th className="py-2.5 px-4 text-right">p95 (ns)</th>
                          <th className="py-2.5 px-4 text-right">p99 (ns)</th>
                          <th className="py-2.5 px-4 text-right">Max (ns)</th>
                          <th className="py-2.5 px-4 text-right">Total (ms)</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-200 font-mono text-xs tabular-nums">
                        {healthReport.operationTimings.map((op) => (
                          <tr key={op.operation} className="hover:bg-slate-50">
                            <td className="py-2.5 px-4 font-medium text-slate-900">{op.operation}</td>
                            <td className="py-2.5 px-4 text-right text-slate-700">{op.count}</td>
                            <td className="py-2.5 px-4 text-right text-slate-700">{op.errors}</td>
                            <td className="py-2.5 px-4 text-right text-slate-900">{Math.round(op.avgNs).toLocaleString()}</td>
                            <td className="py-2.5 px-4 text-right text-slate-700">{Math.round(op.p95Ns).toLocaleString()}</td>
                            <td className="py-2.5 px-4 text-right text-slate-700">{Math.round(op.p99Ns).toLocaleString()}</td>
                            <td className="py-2.5 px-4 text-right text-slate-700">{Math.round(op.maxNs).toLocaleString()}</td>
                            <td className="py-2.5 px-4 text-right text-slate-900">{op.totalMs.toFixed(3)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </div>
              )}

              {analyticsReport && (
                <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
                  <div className="lg:col-span-2 bg-white border border-slate-200 rounded-lg overflow-hidden">
                    <div className="px-5 py-3.5 border-b border-slate-200 flex items-center justify-between text-xs text-slate-500">
                      <span className="font-medium text-slate-900">Java Streams Department Aggregations</span>
                      <span className="font-mono tabular-nums">
                        Avg Duration: {analyticsReport.durationSummary.averageMinutes.toFixed(1)} min · Parallel:{' '}
                        {String(analyticsReport.parallelStreamUsed)}
                      </span>
                    </div>
                    <div className="overflow-x-auto">
                      <table className="w-full text-left border-collapse text-sm">
                        <thead>
                          <tr className="border-b border-slate-200 bg-slate-50 text-xs font-medium text-slate-500">
                            <th className="py-2.5 px-4">Department</th>
                            <th className="py-2.5 px-4 text-right">Total</th>
                            <th className="py-2.5 px-4 text-right">Urgent</th>
                            <th className="py-2.5 px-4 text-right">Active</th>
                            <th className="py-2.5 px-4 text-right">Completed</th>
                            <th className="py-2.5 px-4 text-right">Avg Min</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-200 text-xs tabular-nums">
                          {analyticsReport.byDepartment.map((dept) => (
                            <tr key={dept.department} className="hover:bg-slate-50">
                              <td className="py-2.5 px-4 font-medium text-slate-900">{dept.department}</td>
                              <td className="py-2.5 px-4 text-right font-mono text-slate-900">{dept.totalCount}</td>
                              <td className="py-2.5 px-4 text-right font-mono text-amber-700">{dept.urgentCount}</td>
                              <td className="py-2.5 px-4 text-right font-mono text-slate-700">{dept.activeCount}</td>
                              <td className="py-2.5 px-4 text-right font-mono text-emerald-700">{dept.completedCount}</td>
                              <td className="py-2.5 px-4 text-right font-mono text-slate-700">
                                {dept.averageDurationMinutes.toFixed(1)}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  </div>

                  <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
                    <div className="px-5 py-3.5 border-b border-slate-200 text-xs font-medium text-slate-900">
                      Top Busiest Doctors (Stream Top-K)
                    </div>
                    <div className="overflow-x-auto">
                      <table className="w-full text-left border-collapse text-xs">
                        <thead>
                          <tr className="border-b border-slate-200 bg-slate-50 font-medium text-slate-500">
                            <th className="py-2.5 px-4">Doctor</th>
                            <th className="py-2.5 px-4 text-right">Cases</th>
                            <th className="py-2.5 px-4 text-right">Minutes</th>
                            <th className="py-2.5 px-4 text-right">Urgent</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-200 font-mono tabular-nums">
                          {analyticsReport.topBusiestDoctors.map((doc) => (
                            <tr key={doc.doctorId} className="hover:bg-slate-50">
                              <td className="py-2.5 px-4 font-medium text-slate-900">{doc.doctorId}</td>
                              <td className="py-2.5 px-4 text-right text-slate-900">{doc.bookedCount}</td>
                              <td className="py-2.5 px-4 text-right text-slate-700">{doc.totalMinutes}</td>
                              <td className="py-2.5 px-4 text-right text-amber-700">{doc.urgentCases}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  </div>
                </div>
              )}
            </>
          )}

          {activeNav === 'benchmarks' && (
            <>
              <div className="flex flex-col md:flex-row md:items-end justify-between gap-4">
                <div>
                  <h1 className="text-2xl font-semibold tracking-tight text-slate-900">
                    JVM Collections Benchmark
                  </h1>
                  <p className="text-sm text-slate-500 mt-1">
                    Executes the compiled shaded JAR with JIT warm-up across primary HashMap, secondary index Maps, Sets, and TreeSet range queries.
                  </p>
                </div>

                <div className="flex flex-wrap items-center gap-2">
                  <select
                    aria-label="Dataset size"
                    value={benchSize}
                    onChange={(e) => setBenchSize(Number(e.target.value))}
                    className="text-xs font-medium bg-white border border-slate-200 rounded-lg px-3 py-2 text-slate-700"
                  >
                    <option value={10000}>10,000 records</option>
                    <option value={100000}>100,000 records</option>
                    <option value={250000}>250,000 records</option>
                  </select>

                  <select
                    aria-label="Lookup iterations"
                    value={benchIterations}
                    onChange={(e) => setBenchIterations(Number(e.target.value))}
                    className="text-xs font-medium bg-white border border-slate-200 rounded-lg px-3 py-2 text-slate-700"
                  >
                    <option value={2000}>2,000 lookups</option>
                    <option value={10000}>10,000 lookups</option>
                    <option value={25000}>25,000 lookups</option>
                  </select>

                  <button
                    onClick={handleRunBenchmark}
                    disabled={benchLoading}
                    className="px-4 py-2 text-xs font-medium text-white bg-slate-900 hover:bg-slate-800 rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer disabled:opacity-50"
                  >
                    {benchLoading ? 'Running JVM Benchmark...' : 'Run Benchmark'}
                  </button>
                </div>
              </div>

              {benchError && (
                <div className="p-4 bg-rose-50 border border-rose-200 rounded-lg text-sm text-rose-900">
                  {benchError}
                </div>
              )}

              {!benchReport && !benchLoading && (
                <div className="bg-white border border-slate-200 rounded-lg p-8 text-center space-y-3">
                  <Activity className="w-6 h-6 text-slate-400 mx-auto" />
                  <div className="text-sm font-medium text-slate-900">
                    Run a live JVM benchmark to measure collection timings
                  </div>
                  <p className="text-xs text-slate-500 max-w-md mx-auto">
                    Each run performs a 2,500-record warm-up pass before timing bulk inserts, HashMap primary lookups, secondary index retrieval, and NavigableSet range scans.
                  </p>
                  <button
                    onClick={handleRunBenchmark}
                    className="px-4 py-2 text-xs font-medium text-white bg-teal-700 hover:bg-teal-800 rounded-lg cursor-pointer"
                  >
                    Start 100k Benchmark
                  </button>
                </div>
              )}

              {benchReport && (
                <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
                  <div className="px-5 py-3.5 border-b border-slate-200 flex items-center justify-between text-xs text-slate-500">
                    <span className="font-medium text-slate-900">
                      Measured Execution Timings ({benchReport.datasetSize.toLocaleString()} records)
                    </span>
                    <span className="font-mono">
                      Invariants consistent: {String(benchReport.invariantsConsistent)}
                    </span>
                  </div>
                  <table className="w-full text-left border-collapse text-sm">
                    <thead>
                      <tr className="border-b border-slate-200 bg-slate-50 text-xs font-medium text-slate-500">
                        <th className="py-2.5 px-5">Operation</th>
                        <th className="py-2.5 px-5">Backing Structure</th>
                        <th className="py-2.5 px-5 text-right">Measured Timing</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-200">
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Bulk Insert & Multi-Index Build</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">HashMap + 6 Indexes + Sets + TreeSet</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.bulkInsertMs.toFixed(2)} ms ({Math.round(benchReport.insertThroughputPerSec).toLocaleString()} rec/s)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Primary Key Lookup ({benchReport.lookupIterations.toLocaleString()} ops)</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">HashMap&lt;String, Appointment&gt;</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.primaryLookupAvgNs.toFixed(1)} ns/op ({benchReport.primaryLookupTotalMs.toFixed(2)} ms total)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Doctor-Slot Set Conflict Check</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">HashSet&lt;String&gt; bookedDoctorSlotKeys</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.slotConflictCheckAvgNs.toFixed(1)} ns/op ({benchReport.bookedSlotKeyCount.toLocaleString()} keys)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Doctor Secondary Index Lookup</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">Map&lt;Object, Set&lt;ID&gt;&gt;</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.secondaryLookupAvgUs.toFixed(2)} µs/op ({benchReport.secondaryLookupTotalMs.toFixed(2)} ms total)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">4-Hour Window Range Query</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">NavigableSet.subSet (TreeSet)</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.rangeQueryAvgUs.toFixed(2)} µs/op ({benchReport.rangeWindowMatches.toLocaleString()} matches)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Sorted Snapshot (Cold / Warm)</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">Cached List.copyOf(NavigableSet)</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.coldSnapshotMs.toFixed(2)} ms cold / {benchReport.warmSnapshotAvgNs.toFixed(1)} ns warm
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Urgent Priority Sorted View Read</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">Live SortedView List&lt;Appointment&gt;</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.urgentViewReadAvgNs.toFixed(1)} ns/op ({benchReport.urgentQueueSize.toLocaleString()} urgent)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Java Streams Analytics Summary</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">
                          Stream groupingBy / partitioningBy (parallel={String(benchReport.analyticsParallelUsed)})
                        </td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.streamAnalyticsMs.toFixed(2)} ms
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Observability Health Check Snapshot</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">EngineMetricsRegistry + verifyInvariants()</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.healthCheckAvgUs.toFixed(2)} µs/op
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">
                          Concurrent Read/Write Stress ({benchReport.concurrentThreads} threads / {benchReport.concurrentOps.toLocaleString()} ops)
                        </td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">ReentrantReadWriteLock + ReentrantLock</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.concurrentStressMs.toFixed(2)} ms ({Math.round(benchReport.concurrentThroughputOpsPerSec).toLocaleString()} ops/s)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Distinct Department Set Read</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">Unmodifiable LinkedHashSet</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.distinctSetAvgNs.toFixed(1)} ns/op ({benchReport.activeDepartmentCount} depts)
                        </td>
                      </tr>
                      <tr>
                        <td className="py-3 px-5 font-medium text-slate-900">Delete & Atomic Re-Index ({benchReport.deletedCount} records)</td>
                        <td className="py-3 px-5 font-mono text-xs text-slate-600">Primary + Indexes + Sets + TreeSet + Slots</td>
                        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-900">
                          {benchReport.deleteBatchMs.toFixed(2)} ms
                        </td>
                      </tr>
                    </tbody>
                  </table>
                </div>
              )}

              <div className="bg-white border border-slate-200 rounded-lg p-5">
                <div className="flex items-center gap-2 text-sm font-semibold text-slate-900 mb-3">
                  <Database className="w-4 h-4 text-teal-700" />
                  <span>IndexedRepository Complexity Guarantees</span>
                </div>
                <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-4 gap-4 text-xs">
                  <div className="border border-slate-200 rounded-md p-3 space-y-1">
                    <div className="font-semibold text-slate-900">Primary Map</div>
                    <div className="text-slate-500">O(1) average lookup, upsert, and removal via HashMap&lt;ID, T&gt;.</div>
                  </div>
                  <div className="border border-slate-200 rounded-md p-3 space-y-1">
                    <div className="font-semibold text-slate-900">Secondary Index Maps</div>
                    <div className="text-slate-500">O(1 + k) bucket retrieval per department, doctor, status, or date.</div>
                  </div>
                  <div className="border border-slate-200 rounded-md p-3 space-y-1">
                    <div className="font-semibold text-slate-900">Distinct Value Sets</div>
                    <div className="text-slate-500">O(1) active department and status enumeration without scanning.</div>
                  </div>
                  <div className="border border-slate-200 rounded-md p-3 space-y-1">
                    <div className="font-semibold text-slate-900">NavigableSet & List</div>
                    <div className="text-slate-500">O(log N + k) subSet range queries and O(1) warm cached sorted snapshots.</div>
                  </div>
                </div>
              </div>
            </>
          )}

          {activeNav === 'config' && (
            <>
              <div className="flex flex-col md:flex-row md:items-end justify-between gap-4">
                <div>
                  <h1 className="text-2xl font-semibold tracking-tight text-slate-900">
                    Externalized YAML Configuration
                  </h1>
                  <p className="text-sm text-slate-500 mt-1">
                    Test config/booking-config.yml modifications against Java YamlConfigLoader with non-crashing validation.
                  </p>
                </div>

                <div className="flex items-center gap-2">
                  <button
                    onClick={loadConfig}
                    disabled={configLoading}
                    className="px-3.5 py-2 text-xs font-medium text-slate-700 bg-white border border-slate-200 hover:bg-slate-50 rounded-lg cursor-pointer"
                  >
                    Reload Disk YAML
                  </button>
                  <button
                    onClick={handleValidateYaml}
                    disabled={configLoading}
                    className="px-4 py-2 text-xs font-medium text-white bg-slate-900 hover:bg-slate-800 rounded-lg cursor-pointer disabled:opacity-50"
                  >
                    {configLoading ? 'Validating...' : 'Validate with Java Engine'}
                  </button>
                </div>
              </div>

              {configValidation && (
                <div
                  className={`p-4 rounded-lg border text-sm ${
                    configValidation.valid
                      ? 'bg-emerald-50 border-emerald-200 text-emerald-900'
                      : 'bg-rose-50 border-rose-200 text-rose-900'
                  }`}
                >
                  {configValidation.valid ? (
                    <div className="flex flex-wrap items-center gap-3">
                      <span className="font-semibold">Valid Configuration</span>
                      <span aria-hidden="true">·</span>
                      <span>{configValidation.hospitalName}</span>
                      <span aria-hidden="true">·</span>
                      <span className="tabular-nums">{configValidation.departments} departments</span>
                      <span aria-hidden="true">·</span>
                      <span className="tabular-nums">Max {configValidation.maxAppointmentsPerDoctorPerDay} per doctor/day</span>
                    </div>
                  ) : (
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-mono text-xs font-semibold">{configValidation.errorCode}</span>
                      {configValidation.field && (
                        <span className="font-mono text-xs">[{configValidation.field}]</span>
                      )}
                      <span>{configValidation.message}</span>
                    </div>
                  )}
                </div>
              )}

              <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
                <div className="px-4 py-2.5 border-b border-slate-200 bg-slate-50 text-xs font-mono text-slate-600">
                  config/booking-config.yml
                </div>
                <textarea
                  value={yamlContent}
                  onChange={(e) => setYamlContent(e.target.value)}
                  rows={20}
                  spellCheck={false}
                  className="w-full p-4 font-mono text-xs leading-relaxed text-slate-800 bg-white focus:outline-none resize-y"
                />
              </div>
            </>
          )}

          {activeNav === 'tests' && (
            <>
              <div className="flex flex-col md:flex-row md:items-end justify-between gap-4">
                <div>
                  <h1 className="text-2xl font-semibold tracking-tight text-slate-900">
                    Automated JUnit 5 Suite & CI Pipeline
                  </h1>
                  <p className="text-sm text-slate-500 mt-1">
                    Covers empty inputs, 100,000-record datasets, wrong-type guards, and push-triggered GitHub Actions CI.
                  </p>
                </div>

                <button
                  onClick={handleRunTests}
                  disabled={testRunning}
                  className="px-4 py-2 text-xs font-medium text-white bg-slate-900 hover:bg-slate-800 rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer disabled:opacity-50"
                >
                  {testRunning ? 'Running mvn test...' : 'Run JUnit Suite'}
                </button>
              </div>

              <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
                <div className="bg-white border border-slate-200 rounded-lg p-5 space-y-2">
                  <div className="text-sm font-semibold text-slate-900">IndexedRepositoryTest</div>
                  <p className="text-xs text-slate-600 leading-relaxed">
                    Verifies empty repositories, null/blank keys, untyped wrong-type saves/lookups, secondary index & TreeSet updates, 100,000-record batch ingestion, and multi-threaded read/write safety.
                  </p>
                </div>
                <div className="bg-white border border-slate-200 rounded-lg p-5 space-y-2">
                  <div className="text-sm font-semibold text-slate-900">AppointmentBookingServiceAndConfigTest</div>
                  <p className="text-xs text-slate-600 leading-relaxed">
                    Verifies external YAML config validation, malformed/wrong-type YAML rejection, bookedDoctorSlotKeys conflict detection & release, urgent priority view filtering, and AppointmentStatus transitions.
                  </p>
                </div>
                <div className="bg-white border border-slate-200 rounded-lg p-5 space-y-2">
                  <div className="text-sm font-semibold text-slate-900">ConcurrencyAndObservabilityStressTest</div>
                  <p className="text-xs text-slate-600 leading-relaxed">
                    Verifies Java Streams aggregations on empty/invalid/100k datasets, 8-thread concurrent read/write contention invariants, and EngineMetricsRegistry p95/p99 latency & HealthReport thresholds.
                  </p>
                </div>
              </div>

              {testResult && (
                <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
                  <div
                    className={`px-4 py-3 border-b border-slate-200 flex items-center justify-between text-xs font-medium ${
                      testResult.passed ? 'bg-emerald-50 text-emerald-900' : 'bg-rose-50 text-rose-900'
                    }`}
                  >
                    <span>{testResult.passed ? 'All Tests Passed' : 'Test Failure'}</span>
                    <span className="font-mono tabular-nums">{testResult.summary}</span>
                  </div>
                  <pre className="p-4 text-xs font-mono text-slate-700 overflow-x-auto max-h-96 leading-relaxed">
                    {testResult.output}
                  </pre>
                </div>
              )}

              <div className="bg-white border border-slate-200 rounded-lg p-5 space-y-2">
                <div className="text-sm font-semibold text-slate-900">One-Command Execution & CI</div>
                <div className="text-xs text-slate-600 space-y-1.5 font-mono bg-slate-50 border border-slate-200 rounded-md p-3">
                  <div>./run.sh --test --rebuild</div>
                  <div>java -jar target/hospital-booking-engine.jar --config config/booking-config.yml</div>
                  <div>.github/workflows/ci.yml (triggers on: push, pull_request)</div>
                </div>
              </div>
            </>
          )}
        </main>
      </div>

      {/* Book Appointment Modal */}
      {showBookingModal && (
        <div className="fixed inset-0 z-50 bg-slate-900/40 flex items-center justify-center p-4">
          <div className="bg-white border border-slate-200 rounded-xl w-full max-w-lg overflow-hidden">
            <div className="px-5 py-4 border-b border-slate-200 flex items-center justify-between">
              <h2 className="text-base font-semibold text-slate-900">New Appointment</h2>
              <button
                onClick={() => setShowBookingModal(false)}
                aria-label="Close modal"
                className="p-1 text-slate-400 hover:text-slate-700 cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <form onSubmit={handleBookAppointment} className="p-5 space-y-4 text-sm">
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Patient Name</label>
                  <input
                    type="text"
                    required
                    value={formPatientName}
                    onChange={(e) => setFormPatientName(e.target.value)}
                    placeholder="Clara Oswald"
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm"
                  />
                </div>
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Patient ID</label>
                  <input
                    type="text"
                    required
                    value={formPatientId}
                    onChange={(e) => setFormPatientId(e.target.value)}
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm font-mono"
                  />
                </div>
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Department</label>
                  <select
                    value={formDepartment}
                    onChange={(e) => setFormDepartment(e.target.value)}
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm bg-white"
                  >
                    {DEPARTMENTS.map((d) => (
                      <option key={d} value={d}>
                        {d}
                      </option>
                    ))}
                  </select>
                </div>
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Doctor ID</label>
                  <input
                    type="text"
                    required
                    value={formDoctorId}
                    onChange={(e) => setFormDoctorId(e.target.value)}
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm font-mono"
                  />
                </div>
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Scheduled Time</label>
                  <input
                    type="datetime-local"
                    required
                    value={formDateTime}
                    onChange={(e) => setFormDateTime(e.target.value)}
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm font-mono"
                  />
                </div>
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Priority</label>
                  <select
                    value={formPriority}
                    onChange={(e) => setFormPriority(e.target.value as PriorityTier)}
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm bg-white"
                  >
                    <option value="EMERGENCY">EMERGENCY</option>
                    <option value="URGENT">URGENT</option>
                    <option value="ROUTINE">ROUTINE</option>
                    <option value="FOLLOW_UP">FOLLOW_UP</option>
                  </select>
                </div>
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Duration (minutes)</label>
                  <input
                    type="number"
                    min={5}
                    max={240}
                    value={formDuration}
                    onChange={(e) => setFormDuration(Number(e.target.value))}
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm tabular-nums"
                  />
                </div>
                <div>
                  <label className="block text-xs font-medium text-slate-700 mb-1">Clinical Notes</label>
                  <input
                    type="text"
                    value={formNotes}
                    onChange={(e) => setFormNotes(e.target.value)}
                    placeholder="Optional notes"
                    className="w-full px-3 py-2 border border-slate-200 rounded-lg text-sm"
                  />
                </div>
              </div>

              <div className="pt-2 flex items-center justify-end gap-2">
                <button
                  type="button"
                  onClick={() => setShowBookingModal(false)}
                  className="px-4 py-2 text-xs font-medium text-slate-700 bg-white border border-slate-200 hover:bg-slate-50 rounded-lg cursor-pointer"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  className="px-4 py-2 text-xs font-medium text-white bg-teal-700 hover:bg-teal-800 rounded-lg cursor-pointer"
                >
                  Save Appointment
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
