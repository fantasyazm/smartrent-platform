import request from '@/utils/request'
import { getToken } from '@/utils/auth'

export const getAiHistory = (conversationId) =>
  request({ url: '/ai/history', method: 'get', params: { conversationId } })

export const clearAiHistory = (conversationId) =>
  request({ url: '/ai/history', method: 'delete', params: { conversationId } })

export const sendAiChatSync = (data) =>
  request({ url: '/ai/chat', method: 'post', data, timeout: 60000 })

/**
 * 流式 SSE 调用（兼容 Spring AI SseEmitter 逐 chunk 推送）
 */
export async function streamAiChat({ conversationId, messages, scene = 'admin', signal, onChunk, onDone, onError }) {
  const baseApi = import.meta.env.VITE_APP_BASE_API || '/dev-api'
  const token = getToken()
  try {
    const resp = await fetch(`${baseApi}/ai/chat/stream`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {})
      },
      body: JSON.stringify({ conversationId, scene, messages }),
      signal
    })
    if (!resp.ok || !resp.body) {
      throw new Error(`HTTP ${resp.status}`)
    }
    const reader = resp.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''

    const flushEventBlock = (block) => {
      if (!block) return
      const dataLines = []
      for (const line of block.split(/\r?\n/)) {
        if (line.startsWith('data:')) {
          dataLines.push(line.slice(5))
        }
      }
      if (dataLines.length > 0) {
        const piece = dataLines.join('\n')
        if (piece.length > 0) onChunk && onChunk(piece)
      }
    }

    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      const blocks = buffer.split(/\r?\n\r?\n/)
      buffer = blocks.pop() || ''
      for (const block of blocks) {
        flushEventBlock(block)
      }
    }
    if (buffer.trim()) {
      flushEventBlock(buffer)
    }
    onDone && onDone()
  } catch (err) {
    if (err && err.name === 'AbortError') return
    onError && onError(err)
  }
}
