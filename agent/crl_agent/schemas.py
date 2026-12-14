from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator


class Driver(BaseModel):
    model_config = ConfigDict(extra="forbid")
    driver: str
    fact_key: str


class Notional(BaseModel):
    model_config = ConfigDict(extra="forbid")
    value: float = Field(gt=0)
    unit: Literal["USD"]


class Action(BaseModel):
    model_config = ConfigDict(extra="forbid")
    type: Literal["BUY_PROTECTION", "SELL_PROTECTION", "REDUCE_POSITION", "NO_ACTION"]
    target: str | None = None
    notional: Notional | None = None
    tenorYears: int | None = None

    @model_validator(mode="after")
    def shape_by_type(self):
        if self.type == "NO_ACTION":
            if any(v is not None for v in (self.target, self.notional, self.tenorYears)):
                raise ValueError("NO_ACTION permits only type")
        elif self.target is None or self.notional is None or self.tenorYears is None:
            raise ValueError("action requires target, notional, tenorYears")
        return self


class ProposalAction(BaseModel):
    model_config = ConfigDict(extra="forbid")
    narrative: str = Field(max_length=1200)
    top_drivers: list[Driver] = Field(min_length=1, max_length=3)
    action: Action
    confidence: Literal["LOW", "MEDIUM", "HIGH"]
    open_questions: list[str] = Field(max_length=3)

    @model_validator(mode="after")
    def word_count(self):
        if len(self.narrative.split()) > 120:
            raise ValueError("narrative exceeds 120 words")
        return self
