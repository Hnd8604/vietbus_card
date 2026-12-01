package com.buscard.desktop.ui;

import com.buscard.desktop.service.Errors;
import com.buscard.desktop.service.Inputs;
import com.buscard.desktop.service.ServiceException;
import java.awt.Component;
import java.awt.FlowLayout;
import java.time.LocalDate;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

/** From/to date fields; an empty field means unbounded. */
final class DateRange extends JPanel {

    record Value(LocalDate from, LocalDate to) {
    }

    private final JTextField from = new JTextField(9);
    private final JTextField to = new JTextField(9);

    DateRange(int days) {
        super(new FlowLayout(FlowLayout.LEFT, 6, 0));
        setOpaque(false);
        from.setText(LocalDate.now().minusDays(days - 1L).toString());
        to.setText(LocalDate.now().toString());
        add(new JLabel("Từ:"));
        add(from);
        add(new JLabel("Đến:"));
        add(to);
    }

    /** Null (after telling the operator) when the dates are invalid. */
    Value valueOrWarn(Component owner) {
        try {
            LocalDate a = Inputs.optionalDate("Ngày bắt đầu", from.getText());
            LocalDate b = Inputs.optionalDate("Ngày kết thúc", to.getText());
            if (a != null && b != null && a.isAfter(b)) {
                throw new ServiceException("Ngày bắt đầu phải trước ngày kết thúc");
            }
            return new Value(a, b);
        } catch (ServiceException e) {
            Dialogs.error(owner, Errors.describe(e));
            return null;
        }
    }
}
