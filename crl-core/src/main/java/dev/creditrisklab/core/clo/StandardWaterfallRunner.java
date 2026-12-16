package dev.creditrisklab.core.clo;

import java.util.ArrayList;
import java.util.List;

/** Standard fee, sequential note-interest, coverage-test, and principal waterfall. */
public final class StandardWaterfallRunner extends WaterfallRunner {
    @Override
    protected List<WaterfallStep> interestSteps(Deal deal) {
        List<WaterfallStep> steps = new ArrayList<>();
        steps.add(new PayFee());
        for (int i = 0; i < deal.notes().size(); i++) {
            NoteClass note = deal.notes().get(i);
            steps.add(new PayInterest(note.name()));
            if (note.hasTests()) {
                List<String> paydown = deal.notes().subList(0, i + 1).stream()
                        .map(NoteClass::name).toList();
                steps.add(new CoverageTestStep(note.name(), paydown, note.ocTrigger()));
            }
        }
        steps.add(new ResidualInterestToEquity());
        return steps;
    }

    @Override
    protected List<WaterfallStep> principalSteps(Deal deal) {
        List<String> order = deal.notes().stream().map(NoteClass::name).toList();
        return List.of(new PayPrincipalSequential(order), new ResidualPrincipalToEquity());
    }
}
