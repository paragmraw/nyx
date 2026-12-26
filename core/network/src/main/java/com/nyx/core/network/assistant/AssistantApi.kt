package com.nyx.core.network.assistant

interface AssistantApi {
  suspend fun status(): AssistantStatusDto
  suspend fun listSessions(): List<AssistantSessionSummaryDto>
  suspend fun createSession(title: String? = null): AssistantSessionDetailDto
  suspend fun getSession(sessionId: String): AssistantSessionDetailDto
  suspend fun deleteSession(sessionId: String)
  suspend fun sendMessage(sessionId: String, request: SendMessageRequestDto): SendMessageResponseDto
  suspend fun updateProposal(proposalId: String, request: UpdateProposalRequestDto): AssistantProposalDto
  suspend fun approveProposal(proposalId: String): ApproveProposalResponseDto
  suspend fun rejectProposal(proposalId: String): AssistantProposalDto
  suspend fun listMemories(): List<AssistantMemoryDto>
  suspend fun upsertMemory(request: UpsertMemoryRequestDto): AssistantMemoryDto
  suspend fun deleteMemory(memoryId: String)
}
