"""Lightweight, structured planning skills for Nyx AI."""

from __future__ import annotations

from dataclasses import dataclass

from app.schemas import AssistantMode


@dataclass(frozen=True)
class NyxAiSkill:
    name: str
    description: str
    rubric: str


SKILLS: dict[str, NyxAiSkill] = {
    "general_planning": NyxAiSkill(
        name="general_planning",
        description="Strategic coaching, prioritization, and Q&A.",
        rubric=(
            "Inspect workspace context with tools (including list_countdowns, "
            "list_calendar_events, find_free_time_slots, get_calendar_conflicts_and_duplicates, "
            "and list_user_memories) when helpful before answering. "
            "Treat calendar events as first-class non-task commitments (never duplicate ordinary "
            "meetings or appointments as tasks); use PROMOTE_EVENT_TO_TASK only for actionable "
            "calendar items, and respect cancelled duplicates and conflicts. "
            "Recall and save durable user preferences, recurring goals, or workflow rules "
            "using save_user_memory. Stage a task proposal via stage_task_proposal only when "
            "the user asks for new tasks or a plan. Queue direct client controls via "
            "queue_control_action when the user wants an immediate Nyx action. "
            "Emit a compact artifact via create_chat_artifact (e.g. callout, key_value, or table) "
            "only when structured visual data genuinely clarifies the answer."
        ),
    ),
    "daily_timeblock": NyxAiSkill(
        name="daily_timeblock",
        description="Build a realistic, energy-aware daily schedule around calendar commitments.",
        rubric=(
            "1. Call list_active_tasks, list_habits_and_focus, list_calendar_events, "
            "find_free_time_slots, and get_calendar_conflicts_and_duplicates to inspect tasks, "
            "deduplicated calendar commitments, conflicts, and open time windows.\n"
            "2. Treat calendar events as fixed non-task commitments; flag any real conflicts and "
            "ignore cancelled duplicate mirrors. Only suggest PROMOTE_EVENT_TO_TASK for "
            "actionable calendar candidates (isActionableCandidate=true).\n"
            "3. Select 1-3 highest-leverage tasks (HIGH priority) plus manageable medium/maintenance "
            "items that fit realistic free windows returned by find_free_time_slots.\n"
            "4. Call create_chat_artifact with a `timeline` artifact showing the sequenced day "
            "plan (time slot in badge/value, label as task/meeting, highlight top priorities), "
            "and an optional `callout` artifact if calendar conflicts exist.\n"
            "5. Call stage_task_proposal with crisp tasks, Pomodoro estimates (25m each), and "
            "notes suggesting specific free windows, and/or queue TIME_BLOCK_TASK actions.\n"
            "6. Summarize trade-offs, calendar conflicts, and what you intentionally deferred."
        ),
    ),
    "project_wbs": NyxAiSkill(
        name="project_wbs",
        description="Decompose a goal or project into a Work Breakdown Structure (parent + subtasks).",
        rubric=(
            "1. Check list_projects_and_lists and list_active_tasks to avoid duplicating work "
            "and match existing list names.\n"
            "2. Create one clear parent milestone task (parentTempId: null) and 4-10 concrete, "
            "sequenced subtasks linked via parentTempId.\n"
            "3. Give every task a clear definition of done in notes, realistic Pomodoro estimates, "
            "and explicit priorities.\n"
            "4. Call create_chat_artifact with a `checklist` artifact highlighting key milestones "
            "or launch readiness checks alongside the proposal.\n"
            "5. Call stage_task_proposal with the full hierarchy before summarizing the plan."
        ),
    ),
    "brain_dump_triage": NyxAiSkill(
        name="brain_dump_triage",
        description="Convert unstructured notes into triaged, prioritized tasks.",
        rubric=(
            "1. Check list_projects_and_lists to assign matching listName values where obvious.\n"
            "2. Separate distinct commitments, quick wins, and multi-step items.\n"
            "3. Group related sub-actions under a parent task with parentTempId when helpful.\n"
            "4. Call create_chat_artifact with a compact `checklist` artifact grouping quick wins "
            "or immediate triage decisions when helpful.\n"
            "5. Call stage_task_proposal with clean action-verb titles and priority triage."
        ),
    ),
    "backlog_prune": NyxAiSkill(
        name="backlog_prune",
        description="Audit overdue/stale tasks and queue cleanup control actions.",
        rubric=(
            "1. Call list_active_tasks and list_countdowns to inspect overdue, stale, or "
            "low-leverage tasks relative to upcoming deadlines.\n"
            "2. Categorize items into finish now, reschedule/re-prioritize, or prune/delete.\n"
            "3. Call create_chat_artifact with a `metric_grid` artifact summarizing backlog counts "
            "(active, overdue, stale, prune candidates) and a `callout` or `checklist` highlighting "
            "the highest-impact cleanup decisions.\n"
            "4. Use queue_control_action with COMPLETE_TASK, UPDATE_TASK, or DELETE_TASK "
            "(destructive deletes always require confirmation) so the user can act inline.\n"
            "5. Summarize the audit concisely with key recommendations."
        ),
    ),
    "habit_coach": NyxAiSkill(
        name="habit_coach",
        description="Review habit streaks and today's completions, then suggest check-ins or new habits.",
        rubric=(
            "1. Call list_habits_and_focus and list_user_memories to understand active habits, "
            "streaks, today's completion status, and user goals.\n"
            "2. Highlight uncompleted habits for today and celebrate strong streaks.\n"
            "3. Call create_chat_artifact with a `metric_grid` artifact for key streak/consistency "
            "numbers and a `checklist` artifact tracking today's habit check-ins.\n"
            "4. Use queue_control_action with CHECK_IN_HABIT for overdue daily check-ins or "
            "CREATE_HABIT when recommending a new habit.\n"
            "5. Keep coaching encouraging, specific, and friction-reducing."
        ),
    ),
    "focus_sprint": NyxAiSkill(
        name="focus_sprint",
        description="Select the highest-leverage task and stage a focus sprint in a free window.",
        rubric=(
            "1. Call list_active_tasks, list_habits_and_focus, and find_free_time_slots to pick "
            "the single best next task based on priority, due date, recent focus load, and "
            "available calendar-free time.\n"
            "2. Never schedule a sprint over a busy, non-declined calendar commitment; respect "
            "user preferences and live focus state if present.\n"
            "3. Call create_chat_artifact with a `key_value` artifact displaying sprint parameters "
            "(target task, duration, open window, optional soundscape).\n"
            "4. Call queue_control_action with START_FOCUS including durationMinutes (fitted to "
            "the open slot), taskId/taskTitle, and optional soundscape.\n"
            "5. Briefly explain why this task wins right now and what to defer until after the sprint."
        ),
    ),
    "weekly_review": NyxAiSkill(
        name="weekly_review",
        description="Synthesize tasks, calendar load, habits, focus minutes, and countdowns.",
        rubric=(
            "1. Call list_active_tasks, list_habits_and_focus, list_countdowns, "
            "list_calendar_events, get_calendar_conflicts_and_duplicates, and "
            "list_user_memories to build a complete picture.\n"
            "2. Treat calendar commitments as non-task load; note duplicates cancelled across "
            "providers, flag unresolved conflicts, and surface actionable calendar items for "
            "optional PROMOTE_EVENT_TO_TASK.\n"
            "3. Call create_chat_artifact with a `metric_grid` artifact capturing weekly snapshot "
            "metrics (active tasks, focus minutes, calendar load/conflicts, habits) and a "
            "`callout` or `checklist` artifact for key risks and next-week priorities.\n"
            "4. Summarize wins, bottlenecks, habit consistency, focus capacity, and upcoming "
            "countdown deadlines.\n"
            "5. Stage next-week priorities via stage_task_proposal (and optional control actions "
            "via queue_control_action) for user review."
        ),
    ),
}

MODE_TO_SKILL: dict[AssistantMode, str] = {
    "chat": "general_planning",
    "plan_day": "daily_timeblock",
    "break_down_project": "project_wbs",
    "brain_dump": "brain_dump_triage",
    "backlog_audit": "backlog_prune",
    "habit_coach": "habit_coach",
    "focus_sprint": "focus_sprint",
    "weekly_review": "weekly_review",
}


def select_skill(mode: AssistantMode) -> NyxAiSkill:
    return SKILLS[MODE_TO_SKILL.get(mode, "general_planning")]
