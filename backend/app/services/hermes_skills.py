"""Lightweight, structured planning skills for the Hermes assistant."""

from __future__ import annotations

from dataclasses import dataclass

from app.schemas import AssistantMode


@dataclass(frozen=True)
class HermesSkill:
    name: str
    description: str
    rubric: str


SKILLS: dict[str, HermesSkill] = {
    "general_planning": HermesSkill(
        name="general_planning",
        description="Strategic coaching, prioritization, and Q&A.",
        rubric=(
            "Inspect workspace context with tools when helpful before answering. "
            "Recall and save durable user preferences, recurring goals, or workflow rules "
            "using save_user_memory. Stage a proposal via stage_task_proposal only when "
            "the user asks for actionable tasks or a plan."
        ),
    ),
    "daily_timeblock": HermesSkill(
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
    "project_wbs": HermesSkill(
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
    "brain_dump_triage": HermesSkill(
        name="brain_dump_triage",
        description="Convert unstructured notes into triaged, prioritized tasks.",
        rubric=(
            "1. Check list_projects_and_lists to assign matching listName values where obvious.\n"
            "2. Separate distinct commitments, quick wins, and multi-step items.\n"
            "3. Group related sub-actions under a parent task with parentTempId when helpful.\n"
            "4. Call stage_task_proposal with clean action-verb titles and priority triage."
        ),
    ),
    "backlog_prune": HermesSkill(
        name="backlog_prune",
        description="Audit overdue/active tasks and propose focus priorities.",
        rubric=(
            "1. Call list_active_tasks and inspect priorities and due dates.\n"
            "2. Surface top focus items, stale/low-leverage items, and clear next actions."
        ),
    ),
}

MODE_TO_SKILL: dict[AssistantMode, str] = {
    "chat": "general_planning",
    "plan_day": "daily_timeblock",
    "break_down_project": "project_wbs",
    "brain_dump": "brain_dump_triage",
}


def select_skill(mode: AssistantMode) -> HermesSkill:
    return SKILLS[MODE_TO_SKILL.get(mode, "general_planning")]
