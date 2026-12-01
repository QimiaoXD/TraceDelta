#!/usr/bin/env node
/**
 * TraceDelta Zero-Key Reproducible Demo & Smoke Runner
 *
 * Usage:
 *   node scripts/demo-zero-key.mjs
 *
 * Environment variables (all optional):
 *   TRACEDELTA_API_BASE       default: http://127.0.0.1:8080
 *   TRACEDELTA_UI_BASE        default: http://127.0.0.1:5173
 *   TRACEDELTA_ADMIN_USERNAME default: admin
 *   TRACEDELTA_ADMIN_PASSWORD default: reads from .env or "admin123"
 *   TRACEDELTA_WAIT_SEC       default: 90
 */

import fs from 'node:fs'
import path from 'node:path'

function readDotEnvPassword() {
  try {
    const envPath = path.resolve(process.cwd(), '.env')
    if (!fs.existsSync(envPath)) return null
    const raw = fs.readFileSync(envPath, 'utf8')
    for (const line of raw.split(/\r?\n/)) {
      const trimmed = line.trim()
      if (!trimmed || trimmed.startsWith('#')) continue
      const match = trimmed.match(/^TRACEDELTA_ADMIN_PASSWORD\s*=\s*(.*)$/)
      if (match) {
        return match[1].trim().replace(/^['"]|['"]$/g, '')
      }
    }
  } catch {
    return null
  }
  return null
}

const API_BASE = (process.env.TRACEDELTA_API_BASE || 'http://127.0.0.1:8080').replace(/\/+$/, '')
const UI_BASE = (process.env.TRACEDELTA_UI_BASE || 'http://127.0.0.1:5173').replace(/\/+$/, '')
const ADMIN_USERNAME = process.env.TRACEDELTA_ADMIN_USERNAME || 'admin'
const ADMIN_PASSWORD =
  process.env.TRACEDELTA_ADMIN_PASSWORD || readDotEnvPassword() || 'admin123'
const WAIT_TIMEOUT_MS = Number(process.env.TRACEDELTA_WAIT_SEC || '90') * 1000

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

function assert(condition, message) {
  if (!condition) {
    throw new Error(`Assertion failed: ${message}`)
  }
}

async function waitForBackendHealth() {
  const deadline = Date.now() + WAIT_TIMEOUT_MS
  const healthUrl = `${API_BASE}/actuator/health`
  process.stdout.write(`[1/7] Waiting for backend readiness (${healthUrl}) `)
  while (Date.now() < deadline) {
    try {
      const res = await fetch(healthUrl)
      if (res.ok) {
        const json = await res.json().catch(() => ({}))
        if (!json.status || json.status === 'UP') {
          console.log('OK')
          return
        }
      }
    } catch {
      // Backend still starting up
    }
    process.stdout.write('.')
    await sleep(1000)
  }
  console.log(' TIMEOUT')
  throw new Error(`Backend did not become ready within ${WAIT_TIMEOUT_MS / 1000}s: ${healthUrl}`)
}

async function api(method, endpoint, { token, body } = {}) {
  const headers = { Accept: 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'

  const res = await fetch(`${API_BASE}${endpoint}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  })
  const text = await res.text()
  let parsed
  try {
    parsed = text ? JSON.parse(text) : {}
  } catch {
    throw new Error(`${method} ${endpoint} returned non-JSON (${res.status}): ${text.slice(0, 200)}`)
  }
  if (!res.ok || (parsed.code !== undefined && parsed.code !== 0 && parsed.code !== 'OK')) {
    throw new Error(
      `${method} ${endpoint} failed (HTTP ${res.status}): ${parsed.message || text.slice(0, 200)}`,
    )
  }
  return parsed.data
}

async function ensureMockProvider(token, { name, profile, latencyMs }) {
  const list = await api('GET', '/api/providers', { token })
  const existing = list.find((p) => p.name === name)
  const payload = {
    name,
    providerType: 'MOCK',
    defaultModel: profile,
    mockConfigJson: JSON.stringify({ profile, latencyMs, seed: 42 }),
  }
  if (existing) {
    return api('PUT', `/api/providers/${existing.id}`, { token, body: payload })
  }
  return api('POST', '/api/providers', { token, body: payload })
}

async function ensureStrictPerfGateRule(token) {
  const ruleName = 'demo-strict-perf-zero-regression'
  const rules = await api('GET', '/api/gates/rules?scope=DIFF', { token })
  const existing = rules.find((r) => r.name === ruleName)
  const payload = {
    name: ruleName,
    description: '零 Key 演示严格门禁：要求 100% 公平可比且性能退化用例数 <= 0',
    scope: 'DIFF',
    enabled: true,
    conditions: [
      { metric: 'PERFORMANCE_REGRESSIONS', operator: 'LTE', threshold: 0 },
      { metric: 'FUNCTIONAL_REGRESSIONS', operator: 'LTE', threshold: 0 },
      { metric: 'UNFAIR_CASES', operator: 'LTE', threshold: 0 },
    ],
  }
  if (existing) {
    return api('PUT', `/api/gates/rules/${existing.id}`, { token, body: payload })
  }
  return api('POST', '/api/gates/rules', { token, body: payload })
}

async function runRagMockEval(token, { name, datasetId, corpusId, providerId }) {
  const created = await api('POST', '/api/runs', {
    token,
    body: {
      name,
      datasetId,
      datasetVersionNo: 1,
      targetType: 'RAG',
      providerId,
      ragCorpusId: corpusId,
      ragRetrievalMode: 'HYBRID',
      ragTopK: 3,
      ragHybridAlpha: 0.5,
      concurrency: 6,
      maxAttempts: 2,
      requestTimeoutMs: 15000,
      rateLimitPerSec: 30,
      rateLimitBurst: 30,
      ruleEvalEnabled: true,
      llmJudgeEnabled: false,
    },
  })

  const terminalStatuses = new Set(['COMPLETED', 'PARTIAL_FAILED', 'FAILED', 'CANCELLED'])
  const deadline = Date.now() + 90_000
  while (Date.now() < deadline) {
    const detail = await api('GET', `/api/runs/${created.id}`, { token })
    if (terminalStatuses.has(detail.status)) {
      return detail
    }
    await sleep(300)
  }
  throw new Error(`Eval run #${created.id} (${name}) timed out waiting for terminal status`)
}

async function main() {
  await waitForBackendHealth()

  console.log('[2/7] Authenticating as seed admin...')
  const auth = await api('POST', '/api/auth/login', {
    body: { username: ADMIN_USERNAME, password: ADMIN_PASSWORD },
  })
  const token = auth.token
  assert(Boolean(token), 'JWT token must be returned on login')

  console.log('[3/7] Bootstrapping built-in 24-doc Chinese RAG corpus & 20-case gold dataset...')
  const boot = await api('POST', '/api/rag/corpora/bootstrap-builtin', { token })
  const corpusId = boot.corpus.id
  const datasetId = boot.datasetId
  assert(corpusId > 0 && datasetId > 0, 'Built-in corpusId and datasetId must be valid')

  console.log('[4/7] Preparing deterministic Mock providers (mock-good vs mock-slow)...')
  const goodProvider = await ensureMockProvider(token, {
    name: 'demo-mock-good',
    profile: 'mock-good',
    latencyMs: 15,
  })
  const slowProvider = await ensureMockProvider(token, {
    name: 'demo-mock-slow',
    profile: 'mock-slow',
    latencyMs: 260,
  })

  console.log('[5/7] Running baseline (mock-good) & candidate (mock-slow) RAG evaluations...')
  const stamp = new Date().toISOString().slice(11, 19).replace(/:/g, '')
  const [baseRun, candRun] = await Promise.all([
    runRagMockEval(token, {
      name: `demo-base-mock-good-${stamp}`,
      datasetId,
      corpusId,
      providerId: goodProvider.id,
    }),
    runRagMockEval(token, {
      name: `demo-cand-mock-slow-${stamp}`,
      datasetId,
      corpusId,
      providerId: slowProvider.id,
    }),
  ])
  assert(baseRun.status === 'COMPLETED', `Baseline run must complete, got ${baseRun.status}`)
  assert(candRun.status === 'COMPLETED', `Candidate run must complete, got ${candRun.status}`)
  assert(baseRun.totalCases === 20 && candRun.totalCases === 20, 'Both runs should evaluate 20 cases')

  console.log('[6/7] Creating Regression Diff & evaluating Fail-Closed DIFF Quality Gate...')
  const gateRule = await ensureStrictPerfGateRule(token)
  const diff = await api('POST', '/api/diffs', {
    token,
    body: {
      name: `Zero-Key Demo: mock-good -> mock-slow (${stamp})`,
      baseRunId: baseRun.id,
      candidateRunId: candRun.id,
      gateRuleId: gateRule.id,
    },
  })
  assert(diff.alignedCases === 20, `Expected 20 aligned cases, got ${diff.alignedCases}`)
  assert(diff.fairAlignedCases === 20, `Expected 20 fair aligned cases, got ${diff.fairAlignedCases}`)
  assert(diff.pairedCoverageRatio === 1, `Expected 100% paired coverage, got ${diff.pairedCoverageRatio}`)
  assert(diff.scoringConfigCompatible === true, 'Scoring configs must be compatible')
  assert(
    diff.performanceRegressions > 0,
    `Expected performance regressions > 0, got ${diff.performanceRegressions}`,
  )

  const gateResult = await api('POST', '/api/gates/evaluate', {
    token,
    body: { ruleId: gateRule.id, scope: 'DIFF', targetId: diff.id },
  })
  assert(
    gateResult.status === 'BLOCKED',
    `Expected strict gate to BLOCK performance regression, got ${gateResult.status}`,
  )

  console.log('[7/7] Verifying candidate Trace waterfall & spans...')
  const diffCases = await api('GET', `/api/diffs/${diff.id}/cases`, { token })
  const firstPerfCase =
    diffCases.find((c) => c.performanceRegressed && c.candidateTraceId) ||
    diffCases.find((c) => c.candidateTraceId)
  assert(Boolean(firstPerfCase?.candidateTraceId), 'Candidate traceId must exist for regressed case')

  const trace = await api('GET', `/api/traces/${firstPerfCase.candidateTraceId}`, { token })
  assert(Array.isArray(trace.spans) && trace.spans.length > 0, 'Trace must contain persisted spans')

  const diffOverviewUrl = `${UI_BASE}/diffs/${diff.id}`
  const diffDiagPath = `/diffs/${diff.id}?dim=PERFORMANCE&regressed=1&case=${encodeURIComponent(firstPerfCase.caseKey)}`
  const diffDiagUrl = `${UI_BASE}${diffDiagPath}`
  const traceUrl = `${UI_BASE}/traces/${firstPerfCase.candidateTraceId}?returnTo=${encodeURIComponent(diffDiagPath)}&fromDiff=${diff.id}&fromCase=${encodeURIComponent(firstPerfCase.caseKey)}&side=candidate&focusKind=LLM_CALL`

  console.log('\n====================================================================')
  console.log(' TraceDelta Zero-Key Demo Ready (Verified against live API)')
  console.log('====================================================================')
  console.log(` Dataset / Corpus  : Built-in 24-doc Chinese RAG (dataset #${datasetId}, corpus #${corpusId})`)
  console.log(` Baseline Run      : #${baseRun.id} (${baseRun.name}) avg=${baseRun.avgLatencyMs}ms`)
  console.log(` Candidate Run     : #${candRun.id} (${candRun.name}) avg=${candRun.avgLatencyMs}ms`)
  console.log(` Diff Report       : #${diff.id} (aligned=${diff.fairAlignedCases}/${diff.alignedCases}, perfReg=${diff.performanceRegressions})`)
  console.log(` Quality Gate      : ${gateResult.status} (${gateResult.passedChecks}/${gateResult.totalChecks} checks passed)`)
  console.log(` Sample Trace      : ${firstPerfCase.caseKey} (${trace.spans.length} spans, total=${trace.totalDurationMs}ms)`)
  console.log('--------------------------------------------------------------------')
  console.log(` 1. Diff Report    : ${diffOverviewUrl}`)
  console.log(` 2. Case Diagnosis : ${diffDiagUrl}`)
  console.log(` 3. Trace Waterfall: ${traceUrl}`)
  console.log(` 4. Baseline Run   : ${UI_BASE}/runs/${baseRun.id}`)
  console.log(` 5. Candidate Run  : ${UI_BASE}/runs/${candRun.id}`)
  console.log('====================================================================\n')
}

main().catch((err) => {
  console.error(`\n[ERROR] ${err.message}`)
  process.exit(1)
})
