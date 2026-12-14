from typing import Annotated, Literal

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
    type: Literal["BUY_PROTECTION", "SELL_PROTECTION", "REDUCE_POSITION"] = Field(
        description=("BUY_PROTECTION adds protection and reduces JTD loss and absolute CS01 on a short-protection book; "
                     "SELL_PROTECTION reduces protection and has the opposite directional effect; "
                     "REDUCE_POSITION reduces the existing target position."))
    target: str = Field(description="Security ID or IG/HY bucket for the risk-reducing trade.")
    notional: Notional = Field(description="Positive USD trade size.")
    tenorYears: Literal[1, 3, 5, 7, 10] = Field(description="Available service tenor in years.")


class ProposalAction(BaseModel):
    model_config = ConfigDict(extra="forbid")
    narrative: str = Field(max_length=1200, description="Breach explanation; cite every number only with an existing {f:key} token.")
    top_drivers: list[Driver] = Field(min_length=1, max_length=3, description="One to three drivers grounded in tool-returned facts.")
    action: Action = Field(description="Exactly one risk-reducing trade for this breach.")
    confidence: Literal["LOW", "MEDIUM", "HIGH"] = Field(description="Confidence in the explanation and proposed action.")
    open_questions: list[Annotated[str, Field(max_length=200)]] = Field(
        max_length=3,
        description="0–3 questions, each at most 200 characters; empty if none.",
    )

    @model_validator(mode="after")
    def word_count(self):
        if len(self.narrative.split()) > 120:
            raise ValueError("narrative exceeds 120 words")
        return self
