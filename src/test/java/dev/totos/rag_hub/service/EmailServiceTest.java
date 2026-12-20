package dev.totos.rag_hub.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("EmailService - Password Reset Mail Delivery (Req 5)")
class EmailServiceTest {

    @Mock
    private JavaMailSender mailSender;

    @InjectMocks
    private EmailService emailService;

    @Test
    @DisplayName("builds a SimpleMailMessage with recipient, subject, body and fixed sender, and sends it exactly once")
    void sendSimpleEmail_buildsAndSendsMessage() {
        String resetBody = "your password reset token is this url :   \n http://localhost:5173/reset-password?token=abc";

        emailService.sendSimpleEmail("alice@example.com", "Password reset token", resetBody);

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, times(1)).send(captor.capture());
        SimpleMailMessage sent = captor.getValue();

        assertThat(sent.getTo()).containsExactly("alice@example.com");
        assertThat(sent.getSubject()).isEqualTo("Password reset token");
        assertThat(sent.getText()).isEqualTo(resetBody);
        assertThat(sent.getFrom()).isNotBlank().contains("@");
        assertThat(sent.getCc()).isNull();
        assertThat(sent.getBcc()).isNull();
    }

    @Test
    @DisplayName("wraps SMTP MailException in RuntimeException('Failed to send email') preserving the cause")
    void sendSimpleEmail_mailFailure_isWrapped() {
        MailSendException smtpDown = new MailSendException("SMTP server unreachable");
        doThrow(smtpDown).when(mailSender).send(any(SimpleMailMessage.class));

        assertThatThrownBy(() -> emailService.sendSimpleEmail("bob@example.com", "subject", "body"))
                .isExactlyInstanceOf(RuntimeException.class)
                .hasMessage("Failed to send email")
                .hasCause(smtpDown);
    }

    @Test
    @DisplayName("wraps unexpected runtime failures from the sender as well")
    void sendSimpleEmail_unexpectedFailure_isWrapped() {
        IllegalStateException boom = new IllegalStateException("sender not configured");
        doThrow(boom).when(mailSender).send(any(SimpleMailMessage.class));

        assertThatThrownBy(() -> emailService.sendSimpleEmail("carol@example.com", "s", "b"))
                .hasMessage("Failed to send email")
                .hasRootCause(boom);
    }
}
