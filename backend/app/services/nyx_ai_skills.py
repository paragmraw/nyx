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
            "Inspect workspace context with tools (including list_countdowns and "
            "list_user_memories) when helpful before answering. "
            "Recall and save durable user preferences, recurring goals, or workflow rules "
            "using save_user_memory. Stage a task proposal via stage_task_proposal only when "
            "the user asks for new tasks or a plan. Queue direct client controls via "
            "queue_control_action when the user wants an immediate Nyx action."
        ),
    ),
    "daily_timeblock": NyxAiSkill(
        name="daily_timeblock",
        description="Build a realistic, energy-aware daily schedule with Pomodoro budgets.",
        rubric=(
            "1. Call list_active_tasks and list_habits_and_focus to inspect current commitments "
            "and recent focus capacity.\n"
            "2. Select 1-3 highest-leverage tasks (HIGH priority) plus manageable medium/maintenance "
            "items that fit realistic daily focus capacity.\n"
            "3. Call stage_task_proposal with crisp tasks, Pomodoro estimates (25m each), and "
            "notes suggesting time-of-day blocks.\n"
            "4. Summarize trade-offs and what you intentionally deferred in your final reply."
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
            "4. Call stage_task_proposal with the full hierarchy before summarizing the plan."
        ),
    ),
    "brain_dump_triage": NyxAiSkill(
        name="brain_dump_triage",
        description="Convert unstructured notes into triaged, prioritized tasks.",
        rubric=(
            "1. Check list_projects_and_lists to assign matching listName values where obvious.\n"
            "2. Separate distinct commitments, quick wins, and multi-step items.\n"
            "3. Group related sub-actions under a parent task with parentTempId when helpful.\n"
            "4. Call stage_task_proposal with clean action-verb titles and priority triage."
        ),
    ),
    "backlog_prune": NyxAiSkill(
        name="backlog_prune",
        description="Audit overdue/stale tasks and queue cleanup control actions.",
        rubric=(
            "1. Call list_active_tasks and list_countdowns to inspect overdue, stale, or "
            "low-leverage tasks relative to upcoming deadlines.\n"
            "2. Categorize items into finish now, reschedule/re-prioritize, or prune/delete.\n"
            "3. Use queue_control_action with COMPLETE_TASK, UPDATE_TASK, or DELETE_TASK "
            "(destructive deletes always require confirmation) so the user can act inline.\n"
            "4. Summarize the audit concisely with key recommendations."
        ),
    ),
    "habit_coach": NyxAiSkill(
        name="habit_coach",
        description="Review habit streaks and today's completions, then suggest check-ins or new habits.",
        rubric=(
            "1. Call list_habits_and_focus and list_user_memories to understand active habits, "
            "streaks, today's completion status, and user goals.\n"
            "2. Highlight uncompleted habits for today and celebrate strong streaks.\n"
            "3. Use queue_control_action with CHECK_IN_HABIT for overdue daily check-ins or "
            "CREATE_HABIT when recommending a new habit.\n"
            "4. Keep coaching encouraging, specific, and friction-reducing."
        ),
    ),
    "focus_sprint": NyxAiSkill(
        name="focus_sprint",
        description="Select the highest-leverage task and stage a ready-to-start focus sprint.",
        rubric=(
            "1. Call list_active_tasks and list_habits_and_focus to pick the single best "
            "next task based on priority, due date, and recent focus load.\n"
            "2. Respect user preferences and live focus state if present.\n"
            "3. Call queue_control_action with START_FOCUS including durationMinutes, "
            "taskId/taskTitle, and optional soundscape.\n"
            "4. Briefly explain why this task wins right now and what to defer until after the sprint."
        ),
    ),
    "weekly_review": NyxAiSkill(
        name="weekly_review",
        description="Synthesize tasks, habits, focus minutes, and countdowns into next-week priorities.",
        rubric=(
            "1. Call list_active_tasks, list_habits_and_focus, list_countdowns, and "
            "list_user_memories to build a complete picture.\n"
            "2. Summarize wins, bottlenecks, habit consistency, focus capacity, and upcoming "
            "countdown deadlines.\n"
            "3. Stage next-week priorities via stage_task_proposal (and optional control actions "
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
