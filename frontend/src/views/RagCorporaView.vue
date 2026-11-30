<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  bootstrapBuiltinRagApi,
  deleteRagCorpusApi,
  listRagChunksApi,
  reindexRagCorpusApi,
  searchRagCorpusApi,
  type RagChunkView,
  type RagCorpusView,
  type RagRetrievalResult,
  type RetrievalMode,
} from '../api/rag'
import { useConsoleDataStore } from '../stores/consoleData'
import TdIcon from '../components/TdIcon.vue'
import { formatDateTime } from '../utils/format'
import { retrievalModeLabel } from '../utils/runFormat'

const store = useConsoleDataStore()

const loading = ref(false)
const bootstrapping = ref(false)
const loadError = ref('')

const selectedCorpusId = ref<number | null>(null)
const selectedCorpus = computed(
  () => store.ragCorpora.find((c) => c.id === selectedCorpusId.value) ?? store.ragCorpora[0] ?? null,
)

const chunks = ref<RagChunkView[]>([])
const chunksDrawerVisible = ref(false)
const chunksLoading = ref(false)

const reindexDialogVisible = ref(false)
const reindexing = ref(false)
const reindexForm = reactive({
  embeddingProviderId: null as number | null,
  embeddingModel: '',
})

const searchForm = reactive({
  query: 'Java 21 虚拟线程遇到阻塞 IO 时如何释放平台线程？什么情况下会发生 pinning？',
  mode: 'HYBRID' as RetrievalMode,
  topK: 3,
  hybridAlpha: 0.5,
})
const searching = ref(false)
const searchResult = ref<RagRetrievalResult | null>(null)

async function refresh() {
  loading.value = true
  loadError.value = ''
  try {
    const [corpora] = await Promise.all([store.fetchRagCorpora(), store.fetchProviders()])
    if (!selectedCorpusId.value && corpora.length > 0) {
      selectedCorpusId.value = corpora[0].id
    }
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : '加载 RAG 知识库失败'
  } finally {
    loading.value = false
  }
}

async function handleBootstrapBuiltin() {
  if (bootstrapping.value) return
  bootstrapping.value = true
  try {
    const res = await bootstrapBuiltinRagApi()
    await Promise.all([store.fetchRagCorpora(), store.fetchDatasets()])
    selectedCorpusId.value = res.corpus.id
    ElMessage.success(
      `已就绪内置中文技术知识库（${res.corpus.documentCount} 篇文档 / ${res.corpus.chunkCount} 分块）及基准集「${res.datasetName}」（${res.datasetCaseCount} 题）`,
    )
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '加载内置中文靶场失败')
  } finally {
    bootstrapping.value = false
  }
}

async function openChunksDrawer(corpus: RagCorpusView) {
  selectedCorpusId.value = corpus.id
  chunksDrawerVisible.value = true
  chunksLoading.value = true
  try {
    chunks.value = await listRagChunksApi(corpus.id)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '加载分块失败')
  } finally {
    chunksLoading.value = false
  }
}

function openReindexDialog(corpus: RagCorpusView) {
  selectedCorpusId.value = corpus.id
  reindexForm.embeddingProviderId = corpus.embeddingProviderId
  reindexForm.embeddingModel = corpus.embeddingModel ?? ''
  reindexDialogVisible.value = true
}

async function handleReindex() {
  if (!selectedCorpus.value || reindexing.value) return
  reindexing.value = true
  try {
    await reindexRagCorpusApi(selectedCorpus.value.id, {
      embeddingProviderId: reindexForm.embeddingProviderId,
      embeddingModel: reindexForm.embeddingModel.trim() || null,
    })
    reindexDialogVisible.value = false
    ElMessage.success('向量索引已重建完成')
    await store.fetchRagCorpora()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '重建向量索引失败')
  } finally {
    reindexing.value = false
  }
}

async function handleDeleteCorpus(corpus: RagCorpusView) {
  try {
    await ElMessageBox.confirm(`确认删除知识库「${corpus.name}」及其全部分块？`, '删除知识库', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  await deleteRagCorpusApi(corpus.id)
  ElMessage.success('知识库已删除')
  if (selectedCorpusId.value === corpus.id) {
    selectedCorpusId.value = null
    searchResult.value = null
  }
  await refresh()
}

async function handleSearch() {
  if (!selectedCorpus.value || !searchForm.query.trim() || searching.value) return
  searching.value = true
  try {
    searchResult.value = await searchRagCorpusApi(selectedCorpus.value.id, {
      query: searchForm.query.trim(),
      mode: searchForm.mode,
      topK: searchForm.topK,
      hybridAlpha: searchForm.hybridAlpha,
    })
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '检索失败')
  } finally {
    searching.value = false
  }
}

onMounted(refresh)
</script>

<template>
  <div class="view-stack">
    <div class="page-header">
      <div>
        <h1 class="page-title">中文 RAG 靶场</h1>
        <p class="page-subtitle">
          纯 Java 字符 bigram BM25 + 余弦向量 + 混合检索工作台，内置 24 篇中文技术语料与 20 题基准集（零外部向量库依赖）
        </p>
      </div>
      <div class="header-actions">
        <button type="button" class="btn btn--secondary" @click="refresh">
          <TdIcon name="refresh" :size="14" />
          <span>刷新</span>
        </button>
        <button
          type="button"
          class="btn btn--primary"
          :disabled="bootstrapping"
          @click="handleBootstrapBuiltin"
        >
          <TdIcon name="layers" :size="14" />
          <span>{{ bootstrapping ? '加载中…' : '一键加载内置中文靶场' }}</span>
        </button>
      </div>
    </div>

    <div v-if="loadError" class="error-banner" role="alert">
      <TdIcon name="alert-circle" :size="16" />
      <span>{{ loadError }}</span>
      <button type="button" class="btn btn--secondary btn--sm" @click="refresh">重试</button>
    </div>

    <section class="surface-panel">
      <div v-if="!loading && store.ragCorpora.length === 0" class="empty-state">
        <TdIcon name="layers" :size="28" />
        <p class="empty-title">尚未加载 RAG 知识库</p>
        <p class="empty-desc">点击右上角「一键加载内置中文靶场」，自动导入 24 篇软件工程中文文档（分块落库 MySQL）及配套 20 题含 expected_doc_ids 的基准数据集。</p>
        <button type="button" class="btn btn--primary" :disabled="bootstrapping" @click="handleBootstrapBuiltin">
          一键加载内置中文靶场
        </button>
      </div>

      <div v-else class="table-scroll">
        <table class="td-table">
          <thead>
            <tr>
              <th>知识库名称</th>
              <th>文档 / 分块</th>
              <th>切分参数</th>
              <th>向量索引</th>
              <th>索引时间</th>
              <th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="c in store.ragCorpora"
              :key="c.id"
              :class="{ 'is-selected': selectedCorpus?.id === c.id }"
              @click="selectedCorpusId = c.id"
            >
              <td>
                <div class="cell-primary">
                  {{ c.name }}
                  <span v-if="c.builtin" class="mono-pill" style="margin-left: 6px">BUILTIN</span>
                </div>
                <div v-if="c.description" class="cell-secondary">{{ c.description }}</div>
              </td>
              <td class="mono">{{ c.documentCount }} 篇 / {{ c.chunkCount }} 块</td>
              <td class="mono muted">{{ c.chunkSize }} / overlap {{ c.chunkOverlap }}</td>
              <td class="mono">{{ c.embeddingModel || 'mock-hash-128d' }}</td>
              <td class="mono muted">{{ formatDateTime(c.indexedAt) }}</td>
              <td class="col-actions" @click.stop>
                <button type="button" class="btn btn--ghost btn--sm" @click="openChunksDrawer(c)">分块</button>
                <button type="button" class="btn btn--ghost btn--sm" @click="openReindexDialog(c)">重建向量</button>
                <button type="button" class="btn btn--ghost btn--sm danger-text" @click="handleDeleteCorpus(c)">删除</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- Interactive Retrieval Playground -->
    <section v-if="selectedCorpus" class="surface-panel playground-panel">
      <div class="panel-header">
        <div>
          <h2 class="section-title">在线检索调试台 · {{ selectedCorpus.name }}</h2>
          <p class="section-desc">实时对比 BM25 词法、余弦向量与混合检索召回排序，用于直观调试和论文 E4 实验验证</p>
        </div>
      </div>

      <div class="playground-controls">
        <input
          v-model="searchForm.query"
          class="td-input"
          placeholder="输入中文或中英混合问题…"
          @keyup.enter="handleSearch"
        />
        <select v-model="searchForm.mode" class="td-input mode-select">
          <option value="BM25">BM25（字符 Bigram）</option>
          <option value="VECTOR">VECTOR（余弦相似度）</option>
          <option value="HYBRID">HYBRID（归一化混合）</option>
        </select>
        <label class="inline-num">
          <span>Top-K</span>
          <input v-model.number="searchForm.topK" type="number" min="1" max="10" class="td-input mono num-small" />
        </label>
        <label v-if="searchForm.mode === 'HYBRID'" class="inline-num">
          <span>α</span>
          <input v-model.number="searchForm.hybridAlpha" type="number" min="0" max="1" step="0.1" class="td-input mono num-small" />
        </label>
        <button type="button" class="btn btn--primary" :disabled="searching" @click="handleSearch">
          <TdIcon name="search" :size="14" />
          <span>{{ searching ? '检索中…' : '执行检索' }}</span>
        </button>
      </div>

      <div v-if="searchResult" class="search-results">
        <div class="search-meta mono">
          模式：{{ retrievalModeLabel(searchResult.mode) }} · 耗时：{{ searchResult.latencyMs }} ms · 命中文档：{{ searchResult.retrievedDocIds.join(', ') || '无' }}
        </div>
        <div v-for="chunk in searchResult.chunks" :key="chunk.chunkKey" class="hit-card">
          <div class="hit-top">
            <div class="hit-title">
              <span class="mono-pill">#{{ chunk.rank }}</span>
              <span class="mono-pill">{{ chunk.docId }}</span>
              <strong>{{ chunk.title }}</strong>
            </div>
            <div class="hit-scores mono">
              <span>综合 {{ chunk.score.toFixed(4) }}</span>
              <span v-if="chunk.bm25Score !== null"> · BM25 {{ chunk.bm25Score.toFixed(4) }}</span>
              <span v-if="chunk.vectorScore !== null"> · Vec {{ chunk.vectorScore.toFixed(4) }}</span>
            </div>
          </div>
          <p class="hit-content">{{ chunk.content }}</p>
        </div>
      </div>
    </section>

    <!-- Chunks Drawer -->
    <el-drawer v-model="chunksDrawerVisible" title="知识库分块明细" size="600px">
      <div v-if="chunksLoading" class="muted">加载中…</div>
      <div v-else class="chunk-list">
        <div v-for="c in chunks" :key="c.id" class="hit-card">
          <div class="hit-top">
            <div>
              <span class="mono-pill">{{ c.chunkKey }}</span>
              <strong style="margin-left: 6px">{{ c.title }}</strong>
            </div>
            <span class="mono muted">{{ c.charCount }} 字 · dim {{ c.embeddingDim ?? '—' }}</span>
          </div>
          <p class="hit-content">{{ c.content }}</p>
        </div>
      </div>
    </el-drawer>

    <!-- Reindex Dialog -->
    <el-dialog v-model="reindexDialogVisible" title="重建知识库向量索引" width="480px">
      <div class="form-stack">
        <label class="field-block">
          <span class="field-label">Embedding 渠道（留空使用内置零费用确定性哈希向量）</span>
          <select v-model="reindexForm.embeddingProviderId" class="td-input">
            <option :value="null">内置确定性 Mock 向量（128 维，零费用）</option>
            <option v-for="p in store.providers" :key="p.id" :value="p.id">
              {{ p.name }} ({{ p.providerType === 'MOCK' ? 'Mock' : p.defaultModel }})
            </option>
          </select>
        </label>
        <label v-if="reindexForm.embeddingProviderId" class="field-block">
          <span class="field-label">Embedding 模型名（可选，例如 text-embedding-3-small / BAAI/bge-m3）</span>
          <input v-model="reindexForm.embeddingModel" class="td-input mono" placeholder="留空使用渠道默认模型" />
        </label>
      </div>
      <template #footer>
        <button type="button" class="btn btn--secondary" @click="reindexDialogVisible = false">取消</button>
        <button type="button" class="btn btn--primary" :disabled="reindexing" @click="handleReindex">
          {{ reindexing ? '重建中…' : '开始重建' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.view-stack { display: flex; flex-direction: column; gap: 16px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.page-title { font-size: 22px; font-weight: 600; margin: 0; color: var(--td-text-primary); }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: var(--td-text-secondary); }
.header-actions { display: flex; gap: 8px; }
.surface-panel { background: var(--td-bg-surface); border: 1px solid var(--td-border); border-radius: 8px; overflow: hidden; }
.playground-panel { padding: 16px; display: flex; flex-direction: column; gap: 14px; }
.section-title { font-size: 15px; font-weight: 600; margin: 0; }
.section-desc { font-size: 12px; color: var(--td-text-secondary); margin: 2px 0 0; }
.table-scroll { overflow-x: auto; }
.td-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.td-table th { text-align: left; padding: 10px 14px; font-size: 12px; color: var(--td-text-secondary); background: var(--td-bg-subtle); border-bottom: 1px solid var(--td-border); font-weight: 500; }
.td-table td { padding: 12px 14px; border-bottom: 1px solid var(--td-border); vertical-align: middle; }
.td-table tr.is-selected td { background: var(--td-bg-subtle); }
.td-table tbody tr { cursor: pointer; }
.col-actions { text-align: right; white-space: nowrap; }
.cell-primary { font-weight: 500; color: var(--td-text-primary); }
.cell-secondary { font-size: 12px; color: var(--td-text-muted); margin-top: 2px; }
.mono { font-family: var(--td-font-mono); font-variant-numeric: tabular-nums; }
.muted { color: var(--td-text-secondary); }
.mono-pill { display: inline-block; padding: 2px 6px; border-radius: 4px; font-size: 11px; font-family: var(--td-font-mono); background: var(--td-bg-subtle); border: 1px solid var(--td-border); color: var(--td-text-secondary); }
.danger-text { color: var(--td-danger-text, #be123c); }
.empty-state { padding: 48px 24px; text-align: center; color: var(--td-text-secondary); display: flex; flex-direction: column; align-items: center; gap: 8px; }
.empty-title { font-size: 15px; font-weight: 600; color: var(--td-text-primary); margin: 4px 0 0; }
.empty-desc { max-width: 520px; font-size: 13px; margin: 0 0 8px; }
.playground-controls { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
.playground-controls > .td-input:first-child { flex: 1; min-width: 240px; }
.mode-select { width: 190px; }
.inline-num { display: inline-flex; align-items: center; gap: 6px; font-size: 12px; color: var(--td-text-secondary); }
.num-small { width: 68px; }
.search-results { display: flex; flex-direction: column; gap: 10px; }
.search-meta { font-size: 12px; color: var(--td-text-secondary); }
.hit-card { border: 1px solid var(--td-border); border-radius: 6px; padding: 12px; background: var(--td-bg-subtle); }
.hit-top { display: flex; justify-content: space-between; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 6px; }
.hit-title { display: flex; align-items: center; gap: 6px; font-size: 13px; }
.hit-scores { font-size: 12px; color: var(--td-text-secondary); }
.hit-content { margin: 0; font-size: 13px; line-height: 1.6; color: var(--td-text-primary); }
.chunk-list { display: flex; flex-direction: column; gap: 10px; }
.form-stack { display: flex; flex-direction: column; gap: 12px; }
.field-block { display: flex; flex-direction: column; gap: 6px; }
.field-label { font-size: 12px; font-weight: 500; color: var(--td-text-secondary); }
.td-input { width: 100%; height: 34px; padding: 0 10px; border-radius: 6px; border: 1px solid var(--td-border-strong); background: var(--td-bg-surface); color: var(--td-text-primary); font-size: 13px; outline: none; box-sizing: border-box; }
.td-input:focus { border-color: var(--td-focus); box-shadow: 0 0 0 2px color-mix(in srgb, var(--td-focus) 18%, transparent); }
</style>
