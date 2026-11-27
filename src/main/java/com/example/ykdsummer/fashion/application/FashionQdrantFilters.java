package com.example.ykdsummer.fashion.application;

import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionTextParser;

/** Preserves Boolean trees when the Qdrant converter does not handle standalone Group operands. */
final class FashionQdrantFilters {
    private FashionQdrantFilters() { }

    static Filter.Expression expression(String text) {
        return (Filter.Expression) normalize(new FilterExpressionTextParser().parse(text));
    }

    private static Filter.Operand normalize(Filter.Operand operand) {
        if (operand instanceof Filter.Group group) return normalize(group.content());
        if (operand instanceof Filter.Expression expression) {
            // Qdrant's NOT implementation specifically expects a Group. Preserve
            // that required wrapper while normalizing its contents recursively.
            if (expression.type() == Filter.ExpressionType.NOT) {
                return new Filter.Expression(expression.type(),
                        new Filter.Group((Filter.Expression) normalize(expression.left())));
            }
            return new Filter.Expression(expression.type(), normalize(expression.left()), normalize(expression.right()));
        }
        return operand;
    }
}
