from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator


class Driver(BaseModel):
    model_config = ConfigDict(extra="forbid")
    driver: str = Field(description="Driver name or position identifier supported by the cited tool data.")
    fact_key: str = Field(description="Existing fact-table key that supports this driver.")


class Notional(BaseModel):
    model_config = ConfigDict(extra="forbid")
    value: float = Field(gt=0, description="Positive face amount of the proposed action in US dollars.")
    unit: Literal["USD"] = Field(description="Currency unit for value; always USD.")


class Action(BaseModel):
    model_config = ConfigDict(extra="forbid")
    type: Literal["BUY_PROTECTION", "SELL_PROTECTION", "REDUCE_POSITION", "NO_ACTION"] = Field(
        description=("BUY_PROTECTION adds protection and reduces JTD loss and absolute CS01 on a short-protection book; "
                     "SELL_PROTECTION reduces protection and has the opposite directional effect; "
                     "REDUCE_POSITION reduces the existing target position; NO_ACTION proposes no trade."))
    target: str | None = Field(default=None, description="Security ID or IG/HY bucket for a trade; null for NO_ACTION.")
    notional: Notional | None = Field(default=None, description="Positive USD trade size; null for NO_ACTION.")
    tenorYears: Literal[1, 3, 5, 7, 10] | None = Field(
        default=None, description="Available service tenor in years; null for NO_ACTION.")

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
    narrative: str = Field(max_length=1200, description="Breach explanation; cite every number only with an existing {f:key} token.")
    top_drivers: list[Driver] = Field(min_length=1, max_length=3, description="One to three drivers grounded in tool-returned facts.")
    action: Action = Field(description="One action for this breach, or NO_ACTION with null trade fields.")
    confidence: Literal["LOW", "MEDIUM", "HIGH"] = Field(description="Confidence in the explanation and proposed action.")
    open_questions: list[str] = Field(max_length=3, description="Unresolved questions for the human reviewer; empty if none.")

    @model_validator(mode="after")
    def word_count(self):
        if len(self.narrative.split()) > 120:
            raise ValueError("narrative exceeds 120 words")
        return self
