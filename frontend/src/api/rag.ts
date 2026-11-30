import http, { type ApiResponse } from './http'

export type RetrievalMode = 'BM25' | 'VECTOR' | 'HYBRID'

export interface RagCorpusView {
  id: number
  name: string
  description: string | null
  builtin: boolean
  chunkSize: number
  chunkOverlap: number
  embeddingProviderId: number | null
  embeddingModel: string | null
  documentCount: number
  chunkCount: number
  indexedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface RagChunkView {
  id: number
  corpusId: number
  docId: string
  chunkKey: string
  title: string
  content: string
  charCount: number
  embeddingDim: number | null
  createdAt: string
}

export interface RetrievedChunk {
  chunkId: number
  docId: string
  chunkKey: string
  title: string
  content: string
  rank: number
  score: number
  bm25Score: number | null
  vectorScore: number | null
}

export interface RagRetrievalResult {
  corpusId: number
  mode: RetrievalMode
  topK: number
  hybridAlpha: number
  latencyMs: number
  chunks: RetrievedChunk[]
  retrievedDocIds: string[]
  expectedDocIds: string[]
  missingDocIds: string[]
  hitAtK: boolean | null
  recallAtK: number | null
  mrr: number | null
}

export interface BootstrapBuiltinRagView {
  corpus: RagCorpusView
  datasetId: number
  datasetName: string
  datasetVersionNo: number
  datasetCaseCount: number
}

export interface CreateRagCorpusPayload {
  name: string
  description?: string | null
  chunkSize?: number
  chunkOverlap?: number
  embeddingProviderId?: number | null
  embeddingModel?: string | null
  documents: { docId: string; title: string; content: string }[]
}

export async function bootstrapBuiltinRagApi(): Promise<BootstrapBuiltinRagView> {
  const { data } = await http.post<ApiResponse<BootstrapBuiltinRagView>>('/rag/corpora/bootstrap-builtin')
  return data.data
}

export async function listRagCorporaApi(): Promise<RagCorpusView[]> {
  const { data } = await http.get<ApiResponse<RagCorpusView[]>>('/rag/corpora')
  return data.data
}

export async function createRagCorpusApi(payload: CreateRagCorpusPayload): Promise<RagCorpusView> {
  const { data } = await http.post<ApiResponse<RagCorpusView>>('/rag/corpora', payload)
  return data.data
}

export async function listRagChunksApi(corpusId: number): Promise<RagChunkView[]> {
  const { data } = await http.get<ApiResponse<RagChunkView[]>>(`/rag/corpora/${corpusId}/chunks`)
  return data.data
}

export async function reindexRagCorpusApi(
  corpusId: number,
  payload?: { embeddingProviderId?: number | null; embeddingModel?: string | null },
): Promise<RagCorpusView> {
  const { data } = await http.post<ApiResponse<RagCorpusView>>(
    `/rag/corpora/${corpusId}/reindex`,
    payload ?? {},
  )
  return data.data
}

export async function searchRagCorpusApi(
  corpusId: number,
  payload: {
    query: string
    mode: RetrievalMode
    topK?: number
    hybridAlpha?: number
    expectedDocIds?: string[]
  },
): Promise<RagRetrievalResult> {
  const { data } = await http.post<ApiResponse<RagRetrievalResult>>(
    `/rag/corpora/${corpusId}/search`,
    payload,
  )
  return data.data
}

export async function deleteRagCorpusApi(corpusId: number): Promise<void> {
  await http.delete<ApiResponse<null>>(`/rag/corpora/${corpusId}`)
}
